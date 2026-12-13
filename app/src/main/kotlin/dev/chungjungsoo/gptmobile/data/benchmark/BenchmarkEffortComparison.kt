package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.context.ProfileReasoningPreference
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One accepted factor; profile, permission and the complete fixture corpus stay frozen. */
@Serializable
data class BenchmarkEffortTrial(
    val comparisonId: String,
    val effort: IntelligenceEffort,
    val profileReasoningPreference: ProfileReasoningPreference,
    val profileKey: String,
    val fixtureDigest: String,
    val policy: String = "five-level-effort-comparison-v1"
)

internal fun benchmarkEffortComparisonBatch(
    profile: PlatformV2,
    preference: ProfileReasoningPreference,
    environment: String,
    cases: List<BenchmarkCase>,
    createdAt: Long,
    id: String = UUID.randomUUID().toString(),
    startAt: Int = 0,
    newRunId: () -> String = { UUID.randomUUID().toString() }
): BenchmarkBatch {
    require(cases.isNotEmpty() && id.isNotBlank() && startAt in IntelligenceEffort.entries.indices)
    val frozen = profile.benchmarkSnapshot()
    val policy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1
    val profileKey = benchmarkHash(listOf(Json.encodeToString(PlatformV2.serializer(), frozen), environment, policy, Json.encodeToString(ProfileReasoningPreference.serializer(), preference)).joinToString("\u0000"))
    val fixtureDigest = benchmarkHash(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkCase.serializer()), cases))
    val levels = IntelligenceEffort.entries.let { it.drop(startAt) + it.take(startAt) }
    return BenchmarkBatch(
        id = id,
        mode = BenchmarkMode.STANDARD,
        createdAt = createdAt,
        items = levels.mapIndexed { ordinal, effort ->
            BenchmarkQueueItem(
                ordinal,
                frozen,
                newRunId(),
                benchmarkHash("$profileKey\u0000${effort.name}\u0000$fixtureDigest"),
                effortTrial = BenchmarkEffortTrial(id, effort, preference, profileKey, fixtureDigest)
            )
        },
        executionPolicy = policy,
        caseManifest = cases.toList(),
        fixtureRotationSeed = 0L,
        orderPolicy = "five-level-cyclic-order-v1",
        orderSeed = startAt.toLong(),
        localEnvironment = environment,
        paired = true
    )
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
    val limitations: List<String>
)

@Serializable
data class BenchmarkEffortComparison(
    val comparisonId: String,
    val profileUid: String,
    val matchedInputs: Boolean,
    val allFiveLevelsComplete: Boolean,
    val observations: List<BenchmarkEffortObservation>,
    val limitations: List<String>,
    val scope: String = "Descriptive observations from the recorded task sets. No measured result proves hidden reasoning or general quality; repeat the comparison to assess variability."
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
    val observation: BenchmarkEffortObservation
)

internal fun benchmarkEffortRunProjection(run: BenchmarkRun, metrics: BenchmarkTaskEfficiency = benchmarkTaskEfficiency(run)): BenchmarkEffortRunProjection? {
    val trial = run.effortTrial ?: return null
    val scored = run.samples.filterNot { it.warmup || it.isRunPreparationSample() }
    val executed = scored.filter { it.knownExecuted() && !it.dispositionOnly }.distinctBy { it.testId }
    val binding = benchmarkComparisonBinding(run)
    val manifest = run.caseManifest
    val corpusMatches = manifest != null &&
        manifest.map { it.id }.distinct().size == manifest.size &&
        scored.map { it.testId }.distinct().size == scored.size &&
        scored.all { sample -> manifest.any { it.id == sample.testId } } &&
        benchmarkHash(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkCase.serializer()), manifest)) == trial.fixtureDigest
    val owners = (run.samples.flatMap { it.physicalRequestIds } + run.samples.flatMap { it.runtimeExecutions }.mapNotNull { it.physicalAttemptId }).filter(String::isNotBlank).toSet()
    val limitations = buildList {
        if (!run.finished || run.canceled || run.stoppedReason != null) add("Run did not complete.")
        if (executed.size < manifest.orEmpty().count { !it.warmup }) add("Some tasks have no confirmed execution.")
        if (owners.isEmpty()) add("Physical execution identities were not recorded.")
        if (!run.local && (binding.samplesWithoutObservedRoute > 0 || binding.observedRoutes.size != 1)) add("One serving route was not observed for every task.")
        if (!run.local && (binding.samplesWithoutObservedModel > 0 || binding.observedModels.size != 1)) add("One served model was not observed for every task.")
        if (binding.observedCacheRegime !in setOf("cached", "uncached")) add("Cache conditions are not uniform or fully observed.")
        if (!run.appCommit.matches(Regex("[a-f0-9]{40}")) || run.installedApkSetSha256?.matches(Regex("[a-f0-9]{64}")) != true) add("App source or installed artifact identity is not fully observed.")
        if (metrics.allInElapsedMs == null) add("Complete elapsed time is unavailable.")
        if (metrics.allInApiCostEstimateMicros == null) add("Complete API cost is unavailable.")
        val rounds = executed.flatMap { it.rounds }
        if (rounds.isEmpty() || rounds.any { it.reasoningControls.isEmpty() || it.reasoningControlsTruncated || it.reasoningControls.any { control -> control.requestedIntelligenceEffort != trial.effort.name } }) {
            add("Accepted effort was not recorded on every reasoning-control receipt.")
        }
    }
    return BenchmarkEffortRunProjection(
        run.id, run.profileUid, trial,
        benchmarkHash(listOf(run.profileUid, trial.profileKey, trial.fixtureDigest, trial.profileReasoningPreference, run.executionPolicy, run.appCommit, run.installedApkSetSha256).joinToString("\u0000")),
        corpusMatches, owners, binding.observedRoutes, binding.observedModels, binding.observedCacheRegime,
        BenchmarkEffortObservation(
            run.id, trial.effort, run.finished && !run.canceled && run.stoppedReason == null,
            manifest.orEmpty().count { !it.warmup }, executed.size,
            executed.count { it.outcome == BenchmarkOutcome.PASSED }, executed.count { it.outcome != BenchmarkOutcome.PASSED },
            (manifest.orEmpty().count { !it.warmup } - executed.size).coerceAtLeast(0),
            metrics.allInElapsedMs, metrics.allInPhysicalRequests, metrics.allInInputTokens, metrics.allInOutputTokens,
            metrics.allInApiCostEstimateMicros, metrics.currency,
            executed.flatMap { it.rounds }.flatMap { it.reasoningControls }.mapNotNull { it.transmittedControl }.distinct().sorted(), limitations
        )
    )
}

internal fun benchmarkEffortComparisons(runs: List<BenchmarkRun>): List<BenchmarkEffortComparison> = benchmarkEffortComparisonsFromProjections(
    benchmarkUniqueRuns(runs).mapNotNull { benchmarkEffortRunProjection(it) }
)

internal fun benchmarkEffortComparisonsFromProjections(trials: List<BenchmarkEffortRunProjection>): List<BenchmarkEffortComparison> = trials.distinct()
    .groupBy { it.trial.comparisonId }
    .map { (id, same) ->
        val owners = same.flatMap { it.physicalOwners }
        val sharedExecution = owners.distinct().size != owners.size
        val matched = same.map { it.inputIdentity }.distinct().size == 1 &&
            same.all { it.corpusMatches } &&
            same.map { it.trial.effort }.distinct().size == same.size &&
            same.map { it.runId }.distinct().size == same.size
        val observations = same.sortedBy { it.trial.effort.ordinal }.map { it.observation }
        BenchmarkEffortComparison(
            id,
            same.first().profileUid,
            matched,
            matched && !sharedExecution && observations.map { it.effort }.toSet() == IntelligenceEffort.entries.toSet() && observations.all { it.finished && it.unattempted == 0 },
            observations,
            buildList {
                if (!matched) add("Profile, permission, task corpus or source identity differs; these runs are not a matched comparison.")
                if (sharedExecution) add("Physical execution identities are shared between levels; independent comparison is unavailable.")
                if (observations.map { it.effort }.toSet() != IntelligenceEffort.entries.toSet()) add("All five levels have not been recorded.")
                if (same.map { it.observedRoutes }.distinct().size > 1) add("Observed serving routes changed between levels.")
                if (same.map { it.observedModels }.distinct().size > 1) add("Observed model identities changed between levels.")
                if (same.map { it.cacheRegime }.distinct().size > 1) add("Observed cache conditions changed between levels.")
            }
        )
    }
