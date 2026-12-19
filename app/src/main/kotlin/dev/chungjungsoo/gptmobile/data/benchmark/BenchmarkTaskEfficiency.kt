package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.pricing.ManualPrice
import dev.chungjungsoo.gptmobile.data.pricing.ModelPrice
import dev.chungjungsoo.gptmobile.data.pricing.PriceFreshness
import dev.chungjungsoo.gptmobile.data.pricing.billingProvider
import dev.chungjungsoo.gptmobile.data.pricing.decimalRate
import dev.chungjungsoo.gptmobile.data.pricing.priceContextKey
import dev.chungjungsoo.gptmobile.data.pricing.resolveProfilePrice
import java.math.RoundingMode
import java.util.Currency
import kotlinx.serialization.Serializable

/** Prices are frozen with the run; later settings changes must not rewrite old comparisons. */
@Serializable
data class BenchmarkPricingSnapshot(
    val profileUid: String,
    val provider: String,
    val model: String,
    val currency: String,
    val capturedAt: Long,
    /** Decode older allowance snapshots without promoting their UID-only identity to a route-bound rate. */
    val price: dev.chungjungsoo.gptmobile.data.accounting.ModelPrice? = null,
    val quote: ModelPrice? = null,
    val configKey: String? = null,
    val contextDigest: String? = null,
    val billingOrigin: String? = null,
    val requestModel: String? = null,
    val sourceKind: String? = null,
    val sourceDigest: String? = null
)

internal fun benchmarkPricingSnapshot(
    profile: PlatformV2,
    overrides: List<ManualPrice>,
    entries: List<ModelPrice>,
    now: Long,
    configKey: String,
    executionPolicy: BenchmarkExecutionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
): BenchmarkPricingSnapshot {
    // Benchmarks use interactive requests. Batch rates and batch-only model aliases
    // cannot price that route. Sampling changes leave the saved provider selection intact.
    val request = profile.copy(
        batchMode = false,
        model = if (profile.compatibleType == ClientType.OPENROUTER && executionPolicy != BenchmarkExecutionPolicy.PROFILE_SETTINGS_V1) profile.model.removeSuffix(":batch") else profile.model
    )
    val resolved = resolveProfilePrice(request, overrides, entries, now)?.takeIf { it.sourceUrl.isNotBlank() && benchmarkCurrency(it.currency) != null }
    return BenchmarkPricingSnapshot(
        profile.uid, profile.compatibleType.name, profile.model, resolved?.currency.orEmpty(), now,
        quote = resolved?.copy(sourceUrl = "", extras = resolved.extras.toMap()),
        configKey = configKey,
        contextDigest = benchmarkHash(priceContextKey(request)),
        billingOrigin = billingProvider(request) ?: "CUSTOM",
        requestModel = request.model,
        sourceKind = resolved?.source?.name,
        sourceDigest = resolved?.sourceUrl?.let(::benchmarkHash)
    )
}

private fun benchmarkCurrency(value: String): String? = value.takeIf { it.matches(Regex("[A-Z]{3}")) && runCatching { Currency.getInstance(it) }.isSuccess }

/** A per-run fixture result, never a claim about real-world tasks, invoices or device energy. */
@Serializable
data class BenchmarkTaskEfficiency(
    val recordedTasks: Int,
    val successfulTasks: Int,
    val unsuccessfulTasks: Int,
    val excludedWarmups: Int,
    val excludedUnattempted: Int,
    val elapsedMs: Long?,
    val elapsedMsPerSuccessfulTask: Double?,
    val retryMs: Long?,
    val apiCostEstimateMicros: Long?,
    val apiCostEstimateMicrosPerSuccessfulTask: Double?,
    val currency: String?,
    val pricedTasks: Int,
    val missingTimingTasks: Int,
    val costExclusions: Map<String, Int>,
    val provisional: Boolean,
    val policyVersion: String = "benchmark-task-efficiency-v1",
    val scope: String = "recorded_non_warmup_fixtures_including_failed_attempts",
    val setupElapsedMs: Long? = null,
    val setupPhysicalRequests: Int = 0,
    val setupInputTokens: Long? = null,
    val setupOutputTokens: Long? = null,
    val allInElapsedMs: Long? = null,
    val allInElapsedMsPerSuccessfulTask: Double? = null,
    val allInPhysicalRequests: Int = 0,
    val allInInputTokens: Long? = null,
    val allInOutputTokens: Long? = null,
    val allInApiCostEstimateMicros: Long? = null,
    val allInCostExclusions: Map<String, Int> = emptyMap(),
    val allInScope: String = "one profile run including preparation, readiness, warmups, failures, retries and cleanup; shared experiment preparation is reported once separately",
    val excludedPreparation: Int = 0,
    val assistedRepairAttempts: Int = 0,
    val assistedRepairInputTokens: Long? = null,
    val assistedRepairOutputTokens: Long? = null,
    val assistedRepairElapsedMs: Long? = null,
    val observations: BenchmarkEfficiencyObservations? = null,
    val evidenceScopes: BenchmarkEvidenceScopes? = null,
    val providerReportedCharges: BenchmarkProviderCharges? = null
)

fun benchmarkTaskEfficiency(run: BenchmarkRun): BenchmarkTaskEfficiency {
    val measured = benchmarkDistinctEffortSamples(run.samples.filterNot { it.warmup })
    val preparationSamples = measured.filter { it.isRunPreparationSample() }
    val samples = measured.filterNot {
        it.isRunPreparationSample() ||
            (it.dispositionOnly || it.outcome in setOf(BenchmarkOutcome.SKIPPED, BenchmarkOutcome.UNSUPPORTED)) &&
            it.requestDispatched == false &&
            it.requestAdmitted != true &&
            !it.hasTaskDispatchEvidence()
    }
    // An ambiguous receipt cannot establish aggregate effort or its per-success denominator.
    val ambiguousTasks = benchmarkAmbiguousEffortIdentity(samples)
    val passed = samples.count { it.outcome == BenchmarkOutcome.PASSED }
    val durations = samples.map(::benchmarkMeasuredTaskDuration)
    val elapsed = if (samples.isEmpty() || ambiguousTasks) null else exactNonnegativeSum(durations)
    val retries = if (samples.isEmpty() || ambiguousTasks) null else exactNonnegativeSum(samples.map { it.retryDurationMs.takeIf { duration -> duration >= 0 } })
    val costs = samples.map { benchmarkSampleApiCost(run, it) }
    val cost = if (samples.isEmpty() || ambiguousTasks) null else exactNonnegativeSum(costs.map { it.first })
    val setup = benchmarkReadinessSamples(run)
    val allIn = benchmarkDistinctEffortSamples(setup + run.samples)
    val ambiguousAllIn = benchmarkAmbiguousEffortIdentity(allIn)
    val allInCosts = allIn.map { benchmarkSampleApiCost(run, it) }
    val allInCost = allIn.takeIf { it.isNotEmpty() && !ambiguousAllIn }?.let { exactNonnegativeSum(allInCosts.map { value -> value.first }) }
    val allInElapsed = if (run.finished) benchmarkElapsedBetween(run.startedAt, run.endedAt) else null
    val readinessDuration = run.readiness?.let { benchmarkElapsedBetween(it.startedAt, it.finishedAt) }
    // Older resumed receipts described only the latest setup; the compatibility total retained both.
    val preflightDuration = run.preflightDurationMs ?: run.preparation?.elapsedMs
        ?: run.samples.filter { it.isRunPreparationSample() }.mapNotNull { it.endToEndDurationMs ?: it.durationMs.takeIf { duration -> duration > 0 } }.maxOrNull()
    val setupElapsed = when {
        run.preparation != null && preflightDuration == null -> null
        run.readiness != null && readinessDuration == null -> null
        preflightDuration == null && readinessDuration == null -> null
        else -> exactNonnegativeSum(listOf(preflightDuration ?: 0L, readinessDuration ?: 0L))
    }
    return BenchmarkTaskEfficiency(
        recordedTasks = samples.size,
        successfulTasks = passed,
        unsuccessfulTasks = samples.size - passed,
        excludedWarmups = benchmarkDistinctEffortSamples(run.samples.filter { it.warmup }).size,
        excludedUnattempted = measured.size - samples.size - preparationSamples.size,
        elapsedMs = elapsed,
        elapsedMsPerSuccessfulTask = elapsed?.takeIf { passed > 0 }?.toDouble()?.div(passed),
        retryMs = retries,
        apiCostEstimateMicros = cost,
        apiCostEstimateMicrosPerSuccessfulTask = cost?.takeIf { passed > 0 }?.toDouble()?.div(passed),
        currency = run.pricingSnapshot?.currency?.let(::benchmarkCurrency),
        pricedTasks = costs.count { it.first != null },
        missingTimingTasks = durations.count { it == null },
        costExclusions = costs.mapNotNull { it.second }.groupingBy { it }.eachCount() +
            (if (ambiguousTasks) mapOf("conflicting_effort_identity" to 1) else emptyMap()),
        provisional = ambiguousTasks || ambiguousAllIn || !run.finished || run.canceled || run.stoppedReason != null || run.setupMode == BenchmarkSetupMode.QUICK_RETEST || run.readiness?.reuse != null,
        policyVersion = "benchmark-task-efficiency-v2",
        setupElapsedMs = setupElapsed,
        setupPhysicalRequests = setup.flatMap { it.physicalRequestIds }.distinct().size,
        setupInputTokens = benchmarkMeasuredTokenTotal(setup, input = true),
        setupOutputTokens = benchmarkMeasuredTokenTotal(setup, input = false),
        allInElapsedMs = allInElapsed,
        allInElapsedMsPerSuccessfulTask = allInElapsed?.takeIf { passed > 0 && !ambiguousTasks && !ambiguousAllIn }?.toDouble()?.div(passed),
        allInPhysicalRequests = allIn.flatMap { it.physicalRequestIds }.distinct().size,
        allInInputTokens = benchmarkMeasuredTokenTotal(allIn, input = true),
        allInOutputTokens = benchmarkMeasuredTokenTotal(allIn, input = false),
        allInApiCostEstimateMicros = allInCost,
        allInCostExclusions = allInCosts.mapNotNull { it.second }.groupingBy { it }.eachCount() +
            (if (ambiguousAllIn) mapOf("conflicting_effort_identity" to 1) else emptyMap()),
        excludedPreparation = preparationSamples.size,
        assistedRepairAttempts = allIn.count { it.assistedOutcome?.repair != null },
        assistedRepairInputTokens = allIn.takeUnless { ambiguousAllIn }?.mapNotNull { it.assistedOutcome?.repair }?.takeIf { it.isNotEmpty() }?.let { repairs -> exactNonnegativeSum(repairs.map { it.inputTokens?.toLong()?.takeIf { _ -> it.inputTokenConfidence == "final_reported" } }) },
        assistedRepairOutputTokens = allIn.takeUnless { ambiguousAllIn }?.mapNotNull { it.assistedOutcome?.repair }?.takeIf { it.isNotEmpty() }?.let { repairs -> exactNonnegativeSum(repairs.map { it.outputTokens?.toLong()?.takeIf { _ -> it.outputTokenConfidence == "final_reported" } }) },
        assistedRepairElapsedMs = allIn.takeUnless { ambiguousAllIn }?.mapNotNull { it.assistedOutcome?.repair }?.takeIf { it.isNotEmpty() }?.let { repairs -> exactNonnegativeSum(repairs.map { it.durationMs }) },
        observations = samples.takeUnless { ambiguousTasks }?.let(::benchmarkEfficiencyObservations),
        evidenceScopes = benchmarkEvidenceScopes(run),
        providerReportedCharges = benchmarkProviderCharges(
            allIn,
            allInCost,
            run.pricingSnapshot?.currency,
            completed = run.finished && !run.canceled && run.stoppedReason == null,
            ambiguousIdentity = ambiguousAllIn
        )
    )
}

private fun benchmarkSampleApiCost(run: BenchmarkRun, sample: BenchmarkSample): Pair<Long?, String?> {
    // Delegation includes several independently priced models. Do not apply the primary price
    // to their aggregate usage or hide unreported contributor usage in a partial cost total.
    if (sample.delegation != null || run.mode == BenchmarkMode.DELEGATION) return null to "participant_usage_not_fully_attributed"
    if (sample.requestDispatched == false && !sample.hasTaskDispatchEvidence()) return 0L to null
    if (run.local && run.provider == "LITERT_LM") return 0L to null
    val snapshot = run.pricingSnapshot ?: return null to "price_snapshot_missing"
    if (snapshot.profileUid != run.profileUid || snapshot.provider != run.provider || snapshot.model != run.model) return null to "price_identity_mismatch"
    if (snapshot.configKey == null || snapshot.contextDigest?.matches(Regex("[0-9a-f]{64}")) != true) return null to "price_context_missing"
    if (snapshot.configKey != run.configKey || snapshot.capturedAt != run.startedAt) return null to "price_identity_mismatch"
    val price = snapshot.quote ?: return null to "context_bound_price_missing"
    if (benchmarkCurrency(snapshot.currency) == null || price.currency != snapshot.currency) return null to "currency_unknown"
    if (price.model != snapshot.requestModel || price.provider != snapshot.billingOrigin || !price.valid() || price.freshness(snapshot.capturedAt) == PriceFreshness.EXPIRED || snapshot.sourceKind != price.source.name || snapshot.sourceDigest?.matches(Regex("[0-9a-f]{64}")) != true) return null to "price_evidence_invalid"
    if (price.routingReference || price.conditionalPricing) return null to "route_or_conditional_price_unconfirmed"
    if (sample.reconnectAttempts > 0 && !sample.invocationUsageTracked) return null to "reconnect_usage_incomplete"
    val repair = sample.assistedOutcome?.repair
    val measuredInput: Long
    val measuredOutput: Long
    if (sample.invocationUsageTracked) {
        measuredInput = benchmarkInvocationTokenTotal(sample, input = true) ?: return null to "multi_invocation_usage_incomplete"
        measuredOutput = benchmarkInvocationTokenTotal(sample, input = false) ?: return null to "multi_invocation_usage_incomplete"
    } else {
        if (sample.estimatedTokens || sample.inputTokenConfidence != "final_reported" || sample.outputTokenConfidence != "final_reported" || sample.inputTokens < 0 || sample.outputTokens < 0) return null to "final_usage_missing"
        if (repair != null && (repair.inputTokenConfidence != "final_reported" || repair.outputTokenConfidence != "final_reported" || repair.inputTokens == null || repair.outputTokens == null || repair.inputTokens < 0 || repair.outputTokens < 0)) return null to "assisted_repair_usage_incomplete"
        measuredInput = sample.inputTokens.toLong() + (repair?.inputTokens ?: 0)
        measuredOutput = sample.outputTokens.toLong() + (repair?.outputTokens ?: 0)
    }
    // Currency per million tokens × tokens is already micro-currency. Round only
    // once after both token lanes; preserve decimal precision until the final bound.
    val cost = runCatching {
        requireNotNull(decimalRate(price.inputPerMillion)).multiply(measuredInput.toBigDecimal())
            .add(requireNotNull(decimalRate(price.outputPerMillion)).multiply(measuredOutput.toBigDecimal()))
            .setScale(0, RoundingMode.CEILING).longValueExact()
    }.getOrNull()?.takeIf { it >= 0 }
    return if (cost != null) cost to null else null to "cost_out_of_range"
}

private fun BenchmarkSample.hasTaskDispatchEvidence(): Boolean = knownExecuted() ||
    assistedOutcome?.repair?.requestDispatched == true ||
    requestDispatched == true ||
    physicalRequestIds.isNotEmpty() ||
    providerHttpStatus != null ||
    (delegation?.physicalRequests ?: 0) > 0 ||
    inputTokens > 0 &&
    inputTokenConfidence == "final_reported" ||
    outputTokens > 0 &&
    outputTokenConfidence == "final_reported"

/** Legacy primary and repair timing must both be valid before reconstructing elapsed effort. */
internal fun benchmarkMeasuredTaskDuration(sample: BenchmarkSample): Long? {
    sample.endToEndDurationMs?.let { return it.takeIf { duration -> duration >= 0 } }
    val primary = sample.durationMs.takeIf { it > 0 } ?: return null
    val repair = sample.assistedOutcome?.repair
    return if (repair == null) primary else exactNonnegativeSum(listOf(primary, repair.durationMs))
}

/** Imported or malformed wall-clock bounds must not create a negative or overflowing duration. */
internal fun benchmarkElapsedBetween(start: Long, end: Long?): Long? =
    end?.takeIf { start >= 0 && it >= start }?.minus(start)

private fun exactNonnegativeSum(values: List<Long?>): Long? {
    var total = 0L
    for (value in values) {
        if (value == null || value < 0 || Long.MAX_VALUE - total < value) return null
        total += value
    }
    return total
}

internal fun benchmarkReadinessSamples(run: BenchmarkRun): List<BenchmarkSample> =
    benchmarkDistinctEffortSamples(run.readiness?.checks.orEmpty().mapNotNull { it.sample } + run.readiness?.probes.orEmpty().mapNotNull { it.sample })

// A fixture ID is not a physical execution ID: legacy repetitions can share it.
private fun benchmarkEffortIdentity(sample: BenchmarkSample): Pair<String, List<String>>? =
    sample.attemptId?.takeIf { it.isNotBlank() }?.let { "attempt" to listOf(it) }
        ?: sample.logicalRequestId?.takeIf { it.isNotBlank() }?.let { "logical" to listOf(it) }
        ?: sample.physicalRequestIds.takeIf { it.isNotEmpty() && it.none(String::isBlank) }?.let { "physical" to it.distinct().sorted() }

private fun benchmarkDistinctEffortSamples(samples: List<BenchmarkSample>): List<BenchmarkSample> {
    val seen = HashSet<Pair<Pair<String, List<String>>, BenchmarkSample>>()
    return samples.filter { sample ->
        val identity = benchmarkEffortIdentity(sample)
        identity == null || seen.add(identity to sample)
    }
}

internal fun benchmarkAmbiguousEffortIdentity(samples: List<BenchmarkSample>): Boolean {
    val attempts = HashSet<String>()
    val logicalRequests = HashSet<String>()
    val physical = HashSet<String>()
    return samples.any { sample ->
        // Deduplication uses the strongest identity, but ambiguity must consider every
        // retained identity. Two different attempts can describe the same logical request.
        (sample.attemptId?.takeIf { it.isNotBlank() }?.let { !attempts.add(it) } == true) ||
            (sample.logicalRequestId?.takeIf { it.isNotBlank() }?.let { !logicalRequests.add(it) } == true) ||
            sample.physicalRequestIds.distinct().any { it.isNotBlank() && !physical.add(it) }
    }
}

internal fun benchmarkMeasuredTokenTotal(samples: List<BenchmarkSample>, input: Boolean): Long? {
    val unique = benchmarkDistinctEffortSamples(samples)
    if (benchmarkAmbiguousEffortIdentity(unique)) return null
    return exactNonnegativeSum(
        unique.map { sample ->
            if (sample.invocationUsageTracked) return@map benchmarkInvocationTokenTotal(sample, input)
            val count = if (input) sample.inputTokens else sample.outputTokens
            val confidence = if (input) sample.inputTokenConfidence else sample.outputTokenConfidence
            val repair = sample.assistedOutcome?.repair
            val repairCount = if (input) repair?.inputTokens else repair?.outputTokens
            val repairConfidence = if (input) repair?.inputTokenConfidence else repair?.outputTokenConfidence
            if (repair != null && (repairCount == null || repairCount < 0 || repairConfidence != "final_reported")) {
                null
            } else if (sample.requestDispatched == false && !sample.hasTaskDispatchEvidence()) {
                repairCount?.toLong() ?: 0L
            } else {
                count.toLong().takeIf { count >= 0 && confidence == "final_reported" }?.plus(repairCount ?: 0)
            }
        }
    )
}

@Serializable
data class BenchmarkEngineeringExperimentEffort(
    val experimentId: String,
    val cohortId: String,
    val sharedSetupElapsedMs: Long?,
    val sharedSetupRequests: Int?,
    val wallElapsedMs: Long?,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val physicalGenerationRequests: Int,
    val runIds: List<String>,
    val complete: Boolean,
    val scope: String = "entire paired experiment; shared fixture preparation counted once; failed and canceled model work retained"
)

fun benchmarkEngineeringExperimentEffort(batch: BenchmarkBatch, runs: List<BenchmarkRun>): BenchmarkEngineeringExperimentEffort? {
    val plan = batch.engineeringPlan ?: return null
    val selected = runs.filter { it.batchId == batch.id }
    val plannedIds = batch.items.map { it.runId }
    val observedIds = selected.map { it.id }
    val uniqueMembership = plannedIds.distinct().size == plannedIds.size &&
        observedIds.distinct().size == observedIds.size
    // A set comparison alone hides duplicate runs and unfinished imported receipts.
    val complete = uniqueMembership &&
        plannedIds.isNotEmpty() &&
        batch.items.all { it.terminal } &&
        batch.endedAt != null &&
        selected.all { it.finished && it.endedAt != null } &&
        observedIds.toSet() == plannedIds.toSet()
    val samples = selected.flatMap { benchmarkReadinessSamples(it) + it.samples }
    return BenchmarkEngineeringExperimentEffort(
        plan.id, plan.cohortId, plan.externalSetupMs, plan.externalSetupRequestCount,
        if (complete) benchmarkElapsedBetween(batch.createdAt, batch.endedAt) else null,
        if (uniqueMembership) benchmarkMeasuredTokenTotal(samples, input = true) else null,
        if (uniqueMembership) benchmarkMeasuredTokenTotal(samples, input = false) else null,
        samples.flatMap { it.physicalRequestIds }.distinct().size, selected.map { it.id }, complete
    )
}
