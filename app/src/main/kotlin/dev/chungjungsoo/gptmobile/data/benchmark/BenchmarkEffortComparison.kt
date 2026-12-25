package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import dev.chungjungsoo.gptmobile.data.context.ReasoningPreferenceOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import java.util.UUID
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class BenchmarkEffortReasoningSelection(val title: String) {
    SAVED_PROFILE("Saved profile setting"),
    FOLLOW_SLIDER_EXPERIMENT("Follow slider for this experiment")
}

internal const val BENCHMARK_EFFORT_MAX_REPEATS = 30
private const val BENCHMARK_PAIRED_EFFORT_POLICY = "five-level-paired-effort-comparison-v2"

/** Visit each available form before cycling. Longer campaigns deliberately
 * repeat the same workload, with a distinct seed and run for every block. */
internal fun benchmarkEffortRepeatSeeds(comparisonId: String, repeats: Int, rotationCount: Int): List<Long> {
    require(comparisonId.isNotBlank() && repeats in 1..BENCHMARK_EFFORT_MAX_REPEATS && rotationCount >= minOf(3, repeats))
    val base = benchmarkHash(comparisonId).take(15).toLong(16)
    val firstRotation = Math.floorMod(base, rotationCount.toLong())
    return (0 until repeats).map { base - firstRotation + (firstRotation + it) % rotationCount + (it / rotationCount).toLong() * rotationCount }
}

/** Randomized, reproducible blocks for qualification. Retain the original
 * cyclic schedule for short experiments and saved v2 batches. */
private fun effortAt(id: String, start: Int, repeats: Int, repeat: Int, position: Int): IntelligenceEffort {
    val levels = IntelligenceEffort.standardLevels
    if (repeats <= 3) return levels[(start + repeat + position) % levels.size]
    val block = repeat / levels.size
    val shuffled = levels.sortedBy { benchmarkHash("$id:$block:${it.name}") }
    return shuffled[(start + repeat + position) % levels.size]
}

@Serializable
data class BenchmarkEffortCorpus(val fixtureRotationSeed: Long, val cases: List<BenchmarkCase>) {
    val digest: String get() = benchmarkHash(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkCase.serializer()), cases))
}

@Serializable
data class BenchmarkEffortComparisonPlan(
    val reasoningSelection: BenchmarkEffortReasoningSelection,
    val savedPreference: ProfileReasoningPreference,
    val acceptedPreference: ProfileReasoningPreference,
    val acceptanceIdentity: String,
    val corpora: List<BenchmarkEffortCorpus>,
    val orderStart: Int,
    val policy: String = BENCHMARK_PAIRED_EFFORT_POLICY
)

internal fun benchmarkEffortAcceptedPreference(saved: ProfileReasoningPreference, selection: BenchmarkEffortReasoningSelection): ProfileReasoningPreference = when (selection) {
    BenchmarkEffortReasoningSelection.SAVED_PROFILE -> saved
    BenchmarkEffortReasoningSelection.FOLLOW_SLIDER_EXPERIMENT -> ProfileReasoningPreference(ReasoningMode.AUTO, ReasoningPreferenceOrigin.USER)
}

private fun benchmarkEffortAcceptanceIdentity(saved: ProfileReasoningPreference, accepted: ProfileReasoningPreference, selection: BenchmarkEffortReasoningSelection): String =
    benchmarkHash(listOf(BENCHMARK_PAIRED_EFFORT_POLICY, selection, saved, accepted).joinToString("\u0000"))

/** One accepted factor; profile, permission and the complete fixture corpus stay frozen. */
@Serializable
data class BenchmarkEffortTrial(
    val comparisonId: String,
    val effort: IntelligenceEffort,
    val profileReasoningPreference: ProfileReasoningPreference,
    val profileKey: String,
    val fixtureDigest: String,
    val policy: String = "five-level-effort-comparison-v1",
    val repeatIndex: Int = 0,
    val plannedRepeats: Int = 1,
    val fixtureRotationSeed: Long? = null,
    val reasoningSelection: BenchmarkEffortReasoningSelection? = null,
    val savedReasoningPreference: ProfileReasoningPreference? = null,
    val acceptanceIdentity: String? = null
)

/** Repeat pooling keeps the experimental factor, but does not split independent repeats by campaign ID. */
internal fun benchmarkEffortFactorIdentity(trial: BenchmarkEffortTrial): String = benchmarkHash(
    listOf(trial.policy, trial.effort.name, trial.profileReasoningPreference.mode.name, trial.profileReasoningPreference.origin.name)
        .let { fields -> trial.acceptanceIdentity?.let { fields + "accepted:$it" } ?: fields }.joinToString("\u0000")
)

/** A persisted choice cannot acquire a different permission, corpus or queue membership on resume. */
internal fun benchmarkEffortComparisonIssue(batch: BenchmarkBatch): String? {
    val plan = batch.effortComparisonPlan ?: return if (batch.items.any { it.effortTrial?.policy == BENCHMARK_PAIRED_EFFORT_POLICY }) "Accepted effort comparison plan is missing." else null
    if (plan.policy != BENCHMARK_PAIRED_EFFORT_POLICY || plan.corpora.size !in 1..BENCHMARK_EFFORT_MAX_REPEATS || plan.orderStart !in IntelligenceEffort.standardLevels.indices) return "Effort comparison plan is unsupported."
    if (plan.acceptedPreference != benchmarkEffortAcceptedPreference(plan.savedPreference, plan.reasoningSelection) || plan.acceptanceIdentity != benchmarkEffortAcceptanceIdentity(plan.savedPreference, plan.acceptedPreference, plan.reasoningSelection)) return "Effort comparison reasoning consent changed."
    if (batch.mode != BenchmarkMode.STANDARD || batch.executionPolicy != BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1 || batch.items.size != plan.corpora.size * IntelligenceEffort.standardLevels.size) return "Effort comparison membership changed."
    if (plan.corpora.map { it.fixtureRotationSeed }.distinct().size != plan.corpora.size || plan.corpora.any { it.cases.isEmpty() || it.cases.map { test -> test.id }.distinct().size != it.cases.size } || plan.corpora.map { it.cases.size }.distinct().size != 1) return "Effort comparison repeat corpus is invalid."
    if (batch.caseManifest != plan.corpora.first().cases || batch.fixtureRotationSeed != plan.corpora.first().fixtureRotationSeed || batch.items.map { it.profile }.distinct().size != 1 || batch.items.map { it.runId }.distinct().size != batch.items.size || batch.items.any { it.runId.isBlank() }) return "Effort comparison accepted identity changed."
    val profileKeys = batch.items.map { it.effortTrial?.profileKey }.distinct()
    if (profileKeys.size != 1 || profileKeys.single().isNullOrBlank()) return "Effort comparison profile identity changed."
    val corpusDigests = plan.corpora.map { it.digest }
    batch.items.forEachIndexed { ordinal, item ->
        val repeat = ordinal / IntelligenceEffort.standardLevels.size
        val corpus = plan.corpora[repeat]
        val effort = effortAt(batch.id, plan.orderStart, plan.corpora.size, repeat, ordinal % IntelligenceEffort.standardLevels.size)
        val trial = item.effortTrial ?: return "Effort comparison trial is missing."
        if (item.ordinal != ordinal || trial.comparisonId != batch.id || trial.effort != effort || trial.policy != plan.policy || trial.repeatIndex != repeat || trial.plannedRepeats != plan.corpora.size || trial.fixtureRotationSeed != corpus.fixtureRotationSeed || trial.fixtureDigest != corpusDigests[repeat] || trial.reasoningSelection != plan.reasoningSelection || trial.savedReasoningPreference != plan.savedPreference || trial.profileReasoningPreference != plan.acceptedPreference || trial.acceptanceIdentity != plan.acceptanceIdentity) return "Effort comparison trial does not match the accepted plan."
    }
    return null
}

internal fun benchmarkEffortCaseManifest(batch: BenchmarkBatch, item: BenchmarkQueueItem): List<BenchmarkCase>? {
    benchmarkEffortComparisonIssue(batch)?.let { error(it) }
    if (batch.effortComparisonPlan != null) {
        val admitted = batch.items.singleOrNull { it.runId == item.runId }
        check(admitted != null && admitted.ordinal == item.ordinal && admitted.profile == item.profile && admitted.effortTrial == item.effortTrial) { "Effort comparison item is not an accepted member." }
    }
    return batch.effortComparisonPlan?.corpora?.get(requireNotNull(item.effortTrial).repeatIndex)?.cases ?: batch.caseManifest
}

internal fun benchmarkEffortComparisonBatch(
    profile: PlatformV2,
    preference: ProfileReasoningPreference,
    environment: String,
    cases: List<BenchmarkCase>,
    createdAt: Long,
    id: String = UUID.randomUUID().toString(),
    startAt: Int = 0,
    reasoningSelection: BenchmarkEffortReasoningSelection = BenchmarkEffortReasoningSelection.SAVED_PROFILE,
    repeatCorpora: List<BenchmarkEffortCorpus> = listOf(BenchmarkEffortCorpus(0L, cases)),
    newRunId: () -> String = { UUID.randomUUID().toString() }
): BenchmarkBatch {
    require(cases.isNotEmpty() && id.isNotBlank() && startAt in IntelligenceEffort.standardLevels.indices)
    val frozen = profile.benchmarkSnapshot()
    val policy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
    val accepted = benchmarkEffortAcceptedPreference(preference, reasoningSelection)
    val consent = benchmarkEffortAcceptanceIdentity(preference, accepted, reasoningSelection)
    val corpora = repeatCorpora.map { it.copy(cases = it.cases.toList()) }
    require(corpora.size in 1..BENCHMARK_EFFORT_MAX_REPEATS && corpora.first().cases == cases)
    val plan = BenchmarkEffortComparisonPlan(reasoningSelection, preference, accepted, consent, corpora, startAt)
    val profileKey = benchmarkHash(listOf(Json.encodeToString(PlatformV2.serializer(), frozen), environment, policy, consent).joinToString("\u0000"))
    return BenchmarkBatch(
        id = id,
        mode = BenchmarkMode.STANDARD,
        createdAt = createdAt,
        items = corpora.flatMapIndexed { repeat, corpus ->
            IntelligenceEffort.standardLevels.indices.map { position ->
                val ordinal = repeat * IntelligenceEffort.standardLevels.size + position
                val effort = effortAt(id, startAt, corpora.size, repeat, position)
                BenchmarkQueueItem(
                    ordinal,
                    frozen,
                    newRunId(),
                    benchmarkHash("$profileKey\u0000${effort.name}\u0000${corpus.digest}"),
                    effortTrial = BenchmarkEffortTrial(id, effort, accepted, profileKey, corpus.digest, plan.policy, repeat, corpora.size, corpus.fixtureRotationSeed, reasoningSelection, preference, consent)
                )
            }
        },
        executionPolicy = policy,
        caseManifest = cases.toList(),
        fixtureRotationSeed = corpora.first().fixtureRotationSeed,
        orderPolicy = if (corpora.size > 3) "five-level-randomized-blocks-v3" else "five-level-paired-cyclic-order-v2",
        orderSeed = startAt.toLong(),
        localEnvironment = environment,
        paired = true,
        effortComparisonPlan = plan
    ).also { require(benchmarkEffortComparisonIssue(it) == null) { benchmarkEffortComparisonIssue(it).orEmpty() } }
}

/** The standard and readiness paths carry the same accepted comparison preference. */
internal fun BenchmarkRequestContext.withEffortTrial(trial: BenchmarkEffortTrial?): BenchmarkRequestContext = if (trial == null) {
    this
} else {
    BenchmarkRequestContext(
        executionPolicy, responseSchemaJson, requestDeadlineMs, readinessProbe, structuredOutputMode,
        verifiedStructuredCompatibilityKey, plannedRequestCategories, outputBudgetPolicy, outputBudget,
        intelligenceEffort = trial.effort, profileReasoningPreference = trial.profileReasoningPreference
    )
}

@Serializable
data class BenchmarkEffortQuality(
    val customScore: Double? = null,
    val customScorePolicy: String? = null,
    val customScoreEvaluated: Int? = null,
    val customScorePlanned: Int? = null,
    val questionsCorrect: Int? = null,
    val questionsGraded: Int? = null,
    val questionsPlanned: Int? = null,
    val uniqueQuestionForms: Int? = null,
    val uniqueQuestionFamilies: Int? = null,
    val originalWorkflowDelivered: Int? = null,
    val originalWorkflowObserved: Int? = null,
    val workflowPlanned: Int? = null,
    val workflowCompleted: Int? = null,
    val workflowObserved: Int? = null,
    val recoveredWorkflows: Int? = null,
    val recoveryObserved: Int? = null,
    val assistedDeliveries: Int? = null,
    val companionPolicies: List<String> = emptyList(),
    val companionObservedCases: Int? = null,
    val companionGradedProjections: Int? = null,
    val companionPassedProjections: Int? = null,
    val companionCorrectedFields: Int? = null,
    val companionProviderRequests: Int? = null
)

@Serializable
data class BenchmarkEffortObservation(
    val runId: String,
    val effort: IntelligenceEffort,
    val finished: Boolean,
    val planned: Int,
    val executed: Int,
    val passed: Int,
    val failed: Int,
    val unattempted: Int,
    val allInElapsedMs: Long?,
    val physicalRequests: Int,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val estimatedCostMicros: Long?,
    val currency: String?,
    val serializedReasoningControls: List<String>,
    val limitations: List<String>,
    val repeatIndex: Int = 0,
    val plannedRepeats: Int = 1,
    val fixtureRotationSeed: Long? = null,
    val quality: BenchmarkEffortQuality? = null,
    val setupElapsedMs: Long? = null,
    val setupPhysicalRequests: Int? = null,
    val firstVisibleTextMedianMs: Double? = null,
    val firstVisibleTextObservedCases: Int = 0,
    val local: Boolean? = null,
    val cacheRegime: String? = null,
    val providerReportedCharges: BenchmarkProviderCharges? = null
)

@Serializable
data class BenchmarkEffortVariation(
    val observedRuns: Int,
    val median: Double?,
    val minimum: Double?,
    val maximum: Double?,
    val sampleStandardDeviation: Double?,
    val scope: String = "Descriptive run-level variation; repeats and rotated forms remain correlated task families, not independent population samples."
)

internal fun benchmarkEffortVariation(values: List<Double>): BenchmarkEffortVariation {
    val sorted = values.filter { it.isFinite() }.sorted()
    val median = if (sorted.isEmpty()) {
        null
    } else if (sorted.size % 2 == 0) {
        (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
    } else {
        sorted[sorted.size / 2]
    }
    val deviation = sorted.takeIf { it.size > 1 }?.let { data ->
        val mean = data.average()
        sqrt(data.sumOf { (it - mean) * (it - mean) } / (data.size - 1))
    }
    return BenchmarkEffortVariation(sorted.size, median, sorted.firstOrNull(), sorted.lastOrNull(), deviation)
}

@Serializable
data class BenchmarkEffortLevelSummary(
    val effort: IntelligenceEffort,
    val recordedRuns: Int,
    val completedRuns: Int,
    val plannedRuns: Int,
    val strictPassed: Int,
    val plannedCases: Int,
    val executedCases: Int,
    val customScore: BenchmarkEffortVariation,
    val strictSuccessPercent: BenchmarkEffortVariation,
    val questionAccuracyPercent: BenchmarkEffortVariation,
    val allInElapsedMs: BenchmarkEffortVariation,
    val physicalRequests: Int
)

@Serializable
data class BenchmarkEffortComparison(
    val comparisonId: String,
    val profileUid: String,
    val matchedInputs: Boolean,
    val allFiveLevelsComplete: Boolean,
    val observations: List<BenchmarkEffortObservation>,
    val limitations: List<String>,
    val scope: String = "Descriptive observations from synthetic questions and offline workflow simulations. Repeated runs and rotated forms share task families. No result proves hidden reasoning, provider acceptance or live engineering capability.",
    val plannedRepeats: Int = 1,
    val recordedRepeats: Int = 0,
    val completePairedRepeats: Int = 0,
    val levels: List<BenchmarkEffortLevelSummary> = emptyList(),
    val reasoningSelection: BenchmarkEffortReasoningSelection? = null,
    val acceptedReasoningPreference: ProfileReasoningPreference? = null
)

/** Retain comparison evidence without keeping full provider payloads during streaming export. */
internal data class BenchmarkEffortRunProjection(
    val runId: String,
    val profileUid: String,
    val trial: BenchmarkEffortTrial,
    val inputIdentity: String,
    val corpusMatches: Boolean,
    val physicalOwners: Set<String>,
    val observedRoutes: List<String>,
    val observedModels: List<String>,
    val cacheRegime: String,
    val observation: BenchmarkEffortObservation,
    val sharedInputIdentity: String? = null
)

internal fun benchmarkEffortRunProjection(run: BenchmarkRun, metrics: BenchmarkTaskEfficiency = benchmarkTaskEfficiency(run), quality: BenchmarkEffortQuality? = null): BenchmarkEffortRunProjection? {
    val trial = run.effortTrial ?: return null
    val scored = run.samples.filterNot { it.warmup || it.isRunPreparationSample() }
    val executed = scored.filter { it.knownExecuted() && !it.dispositionOnly }.distinctBy { it.testId }
    val binding = benchmarkComparisonBinding(run)
    val manifest = run.caseManifest
    val corpusMatches = manifest != null &&
        manifest.map { it.id }.distinct().size == manifest.size &&
        scored.map { it.testId }.distinct().size == scored.size &&
        scored.all { sample -> manifest.any { !it.warmup && it.id == sample.testId } } &&
        benchmarkHash(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkCase.serializer()), manifest)) == trial.fixtureDigest &&
        (trial.fixtureRotationSeed == null || trial.fixtureRotationSeed == run.fixtureRotationSeed)
    val owners = (run.samples.flatMap { it.physicalRequestIds } + run.samples.flatMap { it.runtimeExecutions }.mapNotNull { it.physicalAttemptId }).filter(String::isNotBlank).toSet()
    val visible = executed.mapNotNull { it.firstTextMs?.takeIf { value -> value >= 0 }?.toDouble() }
    val limitations = buildList {
        if (!run.finished || run.canceled || run.stoppedReason != null) add("Run did not complete.")
        if (executed.size < manifest.orEmpty().count { !it.warmup }) add("Some tasks have no confirmed execution.")
        if (owners.isEmpty()) add("Physical execution identities were not recorded.")
        if (!run.local && (binding.samplesWithoutObservedRoute > 0 || binding.observedRoutes.size != 1)) add("One serving route was not observed for every task.")
        if (!run.local && (binding.samplesWithoutObservedModel > 0 || binding.observedModels.size != 1)) add("One served model was not observed for every task.")
        if (binding.observedCacheRegime !in setOf("cached", "uncached")) add("Cache conditions are not uniform or fully observed.")
        if (!run.appCommit.matches(Regex("[a-f0-9]{40}")) || run.installedApkSetSha256?.matches(Regex("[a-f0-9]{64}")) != true) add("App source or installed artifact identity is not fully observed.")
        if (metrics.allInElapsedMs == null) add("Complete elapsed time is unavailable.")
        if (metrics.allInApiCostEstimateMicros == null) {
            add("Complete token-price estimate is unavailable.")
            val reasons = metrics.allInCostExclusions.filterValues { it > 0 }.keys.map { code ->
                when (code) {
                    "price_snapshot_missing", "context_bound_price_missing" -> "no frozen price snapshot for this request route"
                    "price_identity_mismatch", "price_context_missing", "price_evidence_invalid" -> "price identity, freshness or source evidence is incomplete"
                    "route_or_conditional_price_unconfirmed" -> "serving route or conditional price is unconfirmed"
                    "currency_unknown" -> "billing currency is unknown"
                    "final_usage_missing", "multi_invocation_usage_incomplete", "reconnect_usage_incomplete", "assisted_repair_usage_incomplete", "participant_usage_not_fully_attributed" -> "final token usage is incomplete for one or more requests or repairs"
                    "conflicting_effort_identity" -> "execution identities conflict"
                    "cost_out_of_range" -> "recorded cost is outside the supported range"
                    else -> "another recorded cost observation is incomplete"
                }
            }.distinct()
            if (reasons.isNotEmpty()) add("Token-price estimate remains unknown because ${reasons.joinToString("; ")}.")
        }
        if (!run.local) add("Native backend, accelerator, device energy and cloud-server memory are not measured by this remote run.")
        if (visible.size < executed.size) add("First visible text timing is missing for some executed cases; buffered and streaming deliveries are not equivalent decode-rate measurements.")
        if (trial.profileReasoningPreference.mode == ReasoningMode.OFF) {
            add("Saved reasoning preference is OFF. This comparison retains that choice; higher app effort can add planning and review without requesting increased provider reasoning.")
        }
        val rounds = executed.flatMap { it.rounds }
        if (rounds.isEmpty() || rounds.any { it.reasoningControls.isEmpty() || it.reasoningControlsTruncated || it.reasoningControls.any { control -> control.requestedIntelligenceEffort != trial.effort.name } }) {
            add("Accepted effort was not recorded on every reasoning-control receipt.")
        }
        if (rounds.flatMap { it.reasoningControls }.none { !it.acknowledgedEffort.isNullOrBlank() }) {
            add("Provider reasoning effort has no recorded acknowledgement; serialized controls do not prove provider acceptance.")
        }
    }
    return BenchmarkEffortRunProjection(
        run.id, run.profileUid, trial,
        benchmarkHash(listOf(run.profileUid, trial.profileKey, trial.fixtureDigest, trial.profileReasoningPreference, trial.acceptanceIdentity, run.executionPolicy, run.appCommit, run.installedApkSetSha256).joinToString("\u0000")),
        corpusMatches, owners, binding.observedRoutes, binding.observedModels, binding.observedCacheRegime,
        BenchmarkEffortObservation(
            run.id, trial.effort, run.finished && !run.canceled && run.stoppedReason == null,
            manifest.orEmpty().count { !it.warmup }, executed.size,
            executed.count { it.outcome == BenchmarkOutcome.PASSED }, executed.count { it.outcome != BenchmarkOutcome.PASSED },
            (manifest.orEmpty().count { !it.warmup } - executed.size).coerceAtLeast(0),
            metrics.allInElapsedMs, metrics.allInPhysicalRequests, metrics.allInInputTokens, metrics.allInOutputTokens,
            metrics.allInApiCostEstimateMicros, metrics.currency,
            executed.flatMap { it.rounds }.flatMap { it.reasoningControls }.mapNotNull { it.transmittedControl }.distinct().sorted(), limitations,
            repeatIndex = trial.repeatIndex, plannedRepeats = trial.plannedRepeats, fixtureRotationSeed = trial.fixtureRotationSeed,
            quality = quality ?: benchmarkEffortQuality(run), setupElapsedMs = metrics.setupElapsedMs, setupPhysicalRequests = metrics.setupPhysicalRequests,
            firstVisibleTextMedianMs = benchmarkEffortVariation(visible).median, firstVisibleTextObservedCases = visible.size,
            local = run.local, cacheRegime = binding.observedCacheRegime,
            providerReportedCharges = metrics.providerReportedCharges
        ),
        sharedInputIdentity = benchmarkHash(listOf(run.profileUid, trial.profileKey, trial.profileReasoningPreference, trial.acceptanceIdentity, run.executionPolicy, run.appCommit, run.installedApkSetSha256).joinToString("\u0000"))
    )
}

internal fun benchmarkEffortComparisons(runs: List<BenchmarkRun>): List<BenchmarkEffortComparison> = benchmarkEffortComparisonsFromProjections(
    benchmarkUniqueRuns(runs).mapNotNull { benchmarkEffortRunProjection(it) }
)

private fun BenchmarkEffortObservation.hasCompleteExecution(): Boolean =
    finished && unattempted == 0 && planned > 0 && executed == planned

private fun pairedEffortVariation(
    repeats: Map<Int, List<BenchmarkEffortRunProjection>>,
    eligible: Set<Int>,
    effort: IntelligenceEffort,
    metric: (BenchmarkEffortObservation) -> Double?
): BenchmarkEffortVariation {
    val values = eligible.mapNotNull { index ->
        val measured = repeats.getValue(index).map { it.trial.effort to metric(it.observation) }
        if (measured.any { (_, value) -> value == null || !value.isFinite() }) {
            null
        } else {
            measured.single { it.first == effort }.second
        }
    }
    return benchmarkEffortVariation(values)
}

internal fun benchmarkEffortComparisonsFromProjections(trials: List<BenchmarkEffortRunProjection>): List<BenchmarkEffortComparison> = trials.distinct()
    .groupBy { it.trial.comparisonId }
    .map { (id, same) ->
        val owners = same.flatMap { it.physicalOwners }
        val sharedExecution = owners.distinct().size != owners.size
        val repeats = same.groupBy { it.trial.repeatIndex }
        val plannedRepeats = same.first().trial.plannedRepeats
        val matched = plannedRepeats in 1..BENCHMARK_EFFORT_MAX_REPEATS &&
            same.map { listOf(it.profileUid, it.trial.profileKey, it.trial.policy, it.trial.acceptanceIdentity, it.trial.plannedRepeats, it.trial.profileReasoningPreference, it.trial.savedReasoningPreference, it.trial.reasoningSelection, it.sharedInputIdentity) }.distinct().size == 1 &&
            same.all { it.trial.repeatIndex in 0 until plannedRepeats } &&
            repeats.values.all { group -> group.map { it.inputIdentity }.distinct().size == 1 && group.map { it.trial.effort }.distinct().size == group.size && group.map { it.trial.fixtureRotationSeed }.distinct().size == 1 } &&
            (plannedRepeats == 1 || repeats.values.map { it.first().trial.fixtureRotationSeed }.distinct().size == repeats.size) &&
            same.all { it.corpusMatches } &&
            same.map { it.runId }.distinct().size == same.size
        val completeRepeatIndices = if (!matched || sharedExecution) {
            emptySet()
        } else {
            repeats.filterValues { group ->
                group.map { it.trial.effort }.toSet() == IntelligenceEffort.standardLevels.toSet() &&
                    group.all {
                        it.physicalOwners.isNotEmpty() && it.observation.hasCompleteExecution()
                    }
            }.keys
        }
        val completeRepeats = completeRepeatIndices.size
        val observations = same.sortedWith(compareBy({ it.trial.effort.ordinal }, { it.trial.repeatIndex })).map { it.observation }
        val levels = observations.groupBy { it.effort }.map { (effort, recorded) ->
            val complete = recorded.filter { it.hasCompleteExecution() }
            // Each metric uses the same independently executed, observed repeat population
            // for every effort. Raw observations still retain missing measurements.
            BenchmarkEffortLevelSummary(
                effort, recorded.size, complete.size, plannedRepeats,
                recorded.sumOf { it.passed }, recorded.sumOf { it.planned }, recorded.sumOf { it.executed },
                pairedEffortVariation(repeats, completeRepeatIndices, effort) { it.quality?.customScore },
                pairedEffortVariation(repeats, completeRepeatIndices, effort) { run ->
                    run.planned.takeIf { planned ->
                        planned > 0 && run.passed in 0..planned && run.failed == planned - run.passed
                    }?.let { 100.0 * run.passed / it }
                },
                pairedEffortVariation(repeats, completeRepeatIndices, effort) { run ->
                    run.quality?.let { quality ->
                        val planned = quality.questionsPlanned ?: 0
                        val correct = quality.questionsCorrect
                        if (planned > 0 && quality.questionsGraded == planned && correct != null && correct in 0..planned) {
                            100.0 * correct / planned
                        } else {
                            null
                        }
                    }
                },
                pairedEffortVariation(repeats, completeRepeatIndices, effort) { it.allInElapsedMs?.takeIf { elapsed -> elapsed >= 0 }?.toDouble() },
                recorded.sumOf { it.physicalRequests }
            )
        }
        BenchmarkEffortComparison(
            id,
            same.first().profileUid,
            matched,
            matched && completeRepeats == plannedRepeats,
            observations,
            buildList {
                if (!matched) add("Profile, permission, task corpus or source identity differs; these runs are not a matched comparison.")
                if (sharedExecution) add("Physical execution identities are shared between levels or repeats; independent executions are not established.")
                if (completeRepeats != plannedRepeats) {
                    add("Only $completeRepeats/$plannedRepeats paired repeats have all five levels completed with distinct physical execution receipts.")
                    add("Paired distributions exclude incomplete repeats; raw observations and counts retain them.")
                }
                if (levels.any { level ->
                        listOf(level.customScore, level.strictSuccessPercent, level.questionAccuracyPercent, level.allInElapsedMs)
                            .any { it.observedRuns < completeRepeats }
                    }
                ) {
                    add("Each paired metric excludes repeats with missing or invalid values in any effort arm; raw observations remain available.")
                }
                if (same.map { it.observedRoutes }.distinct().size > 1) add("Observed serving routes changed between levels.")
                if (same.map { it.observedModels }.distinct().size > 1) add("Observed model identities changed between levels.")
                if (same.map { it.cacheRegime }.distinct().size > 1) add("Observed cache conditions changed between levels.")
                val controls = observations.map { it.serializedReasoningControls }.distinct()
                if (observations.size > 1 && controls.size == 1 && controls.single().isNotEmpty()) {
                    add("Every level serialized the same provider reasoning controls. The observations cannot establish a comparison of different native reasoning settings.")
                }
                if (same.groupBy { it.trial.effort }.values.all { it.size == 1 }) {
                    add("Each recorded level has one run; repeated matched comparisons are needed to estimate quality and latency variability.")
                }
                if (plannedRepeats > 1) {
                    add("Effort order rotates between paired repeats; $plannedRepeats repeats do not balance all five order positions. Time, route and cache effects remain possible.")
                    add("Rotated prompts share fixture families. More observations do not establish additional independent task families or a statistically reliable quality ranking.")
                    if (repeats.values.map { it.first().trial.fixtureDigest }.distinct().size < repeats.size) add("Some repeats reused an identical task corpus; fresh request IDs do not establish independent questions or an uncached provider execution.")
                }
            },
            plannedRepeats = plannedRepeats, recordedRepeats = repeats.size, completePairedRepeats = completeRepeats,
            levels = levels, reasoningSelection = same.first().trial.reasoningSelection,
            acceptedReasoningPreference = same.first().trial.profileReasoningPreference
        )
    }
