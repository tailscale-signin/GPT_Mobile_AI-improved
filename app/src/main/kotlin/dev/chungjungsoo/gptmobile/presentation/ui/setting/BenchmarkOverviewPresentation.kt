package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatch
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkWorkloadPlanner
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkSuite
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkTaskEfficiency
import dev.chungjungsoo.gptmobile.data.benchmark.replayManifestIssue
import dev.chungjungsoo.gptmobile.data.benchmark.unifiedProfileBenchmarkScore

/** A configuration observation cannot authorize inference or qualify a benchmark score. */
internal data class BenchmarkSetupInspection(
    val profileUid: String,
    val configKey: String,
    val policy: BenchmarkExecutionPolicy,
    val checking: Boolean = true,
    val observedAt: Long? = null,
    val receipt: BenchmarkReadinessReceipt? = null,
    val failure: String? = null
) {
    val configurationPassed: Boolean get() = !checking &&
        failure == null &&
        receipt?.let { observed ->
            val checks = observed.checks
            val headers = checks.filter { it.id == "model_header" }
            checks.singleOrNull { it.id == "configuration" }?.status == BenchmarkReadinessStatus.PASSED &&
                (
                    headers.isEmpty() &&
                        "model_header" !in observed.requiredCheckIds ||
                        headers.singleOrNull()?.status in setOf(BenchmarkReadinessStatus.PASSED, BenchmarkReadinessStatus.NOT_REQUIRED)
                    )
        } == true
}

internal data class BenchmarkPlanPreview(
    val cases: Int,
    val schemaContracts: Int,
    val hasToolWorkflow: Boolean,
    val previousRunId: String? = null,
    val previousElapsedMs: Long? = null,
    val previousPhysicalRequests: Int? = null,
    val previousCostMicros: Long? = null,
    val previousCurrency: String? = null
)

/** Historical observations are labelled as such; they are never a price or time guarantee. */
internal fun benchmarkPlanPreview(configKey: String?, policy: BenchmarkExecutionPolicy, runs: List<BenchmarkRun>): BenchmarkPlanPreview {
    val suite = benchmarkSuite(BenchmarkMode.STANDARD)
    val previous = runs.filter {
        configKey != null &&
            it.configKey == configKey &&
            it.mode == BenchmarkMode.STANDARD &&
            it.suiteVersion == BenchmarkSuiteRegistry.VERSION &&
            it.executionPolicy == policy &&
            it.finished &&
            !it.canceled &&
            !it.resumedFromCheckpoint &&
            it.stoppedReason == null &&
            unifiedProfileBenchmarkScore(it)?.comparable == true
    }.maxByOrNull { it.startedAt }
    val efficiency = previous?.let(::benchmarkTaskEfficiency)
    return BenchmarkPlanPreview(
        cases = suite.size,
        schemaContracts = suite.mapNotNull { it.responseSchemaJson }.distinct().size,
        hasToolWorkflow = suite.any { it.category == "tools" },
        previousRunId = previous?.id,
        previousElapsedMs = efficiency?.allInElapsedMs,
        previousPhysicalRequests = efficiency?.allInPhysicalRequests?.takeIf { it > 0 },
        previousCostMicros = efficiency?.allInApiCostEstimateMicros,
        previousCurrency = efficiency?.currency
    )
}

/** Same model alone is not a controlled repeat. Missing identities remain incompatible. */
internal fun benchmarkRepeatComparisonIssue(current: BenchmarkRun, previous: BenchmarkRun): String? = when {
    current.id == previous.id -> "Choose two different attempts."
    current.mode != previous.mode || current.suiteVersion != previous.suiteVersion -> "The benchmark suites differ."
    !current.configKey.recordedBenchmarkIdentity() || current.configKey != previous.configKey -> "The profile settings or environment changed."
    current.executionPolicy == null || current.executionPolicy != previous.executionPolicy -> "The request policies differ or were not recorded."
    !current.fixtureExecutionPolicy.recordedBenchmarkIdentity() || current.fixtureExecutionPolicy != previous.fixtureExecutionPolicy -> "The fixture execution policies differ or were not recorded."
    current.fixtureRotationSeed == null || current.fixtureRotationSeed != previous.fixtureRotationSeed -> "The fixture rotation differs or was not recorded. Use Repeat same test."
    !current.fixtureManifestHash.recordedBenchmarkIdentity() || current.fixtureManifestHash != previous.fixtureManifestHash -> "The frozen test manifests differ or were not recorded."
    !current.appCommit.recordedBenchmarkIdentity() || current.appCommit != previous.appCommit -> "The app implementation changed or its revision was not recorded."
    current.suiteVersion >= 17 && (current.installedApkSetSha256?.matches(Regex("[a-f0-9]{64}")) != true || current.installedApkSetSha256 != previous.installedApkSetSha256) -> "The installed APK identities differ or were unavailable."
    current.local != previous.local || current.powerPolicy != previous.powerPolicy || current.networkPolicy != previous.networkPolicy -> "The execution conditions differ."
    current.local && (!current.device.recordedBenchmarkIdentity() || current.device != previous.device || !current.deviceBuild.recordedBenchmarkIdentity() || current.deviceBuild != previous.deviceBuild || !current.runtimeVersion.recordedBenchmarkIdentity() || current.runtimeVersion != previous.runtimeVersion) -> "The device or local runtime differs or was not recorded."
    current.local && benchmarkRepeatLocalEvidence(current)?.let { it == benchmarkRepeatLocalEvidence(previous) } != true -> "The observed local model or execution settings differ or were not recorded."
    current.loadRegime != previous.loadRegime || current.cacheRegime != previous.cacheRegime -> "The loading or cache conditions differ."
    dev.chungjungsoo.gptmobile.data.benchmark.benchmarkComparisonBinding(current).identity != dev.chungjungsoo.gptmobile.data.benchmark.benchmarkComparisonBinding(previous).identity -> "The observed model, provider route, per-case caching or output budget policy differs."
    unifiedProfileBenchmarkScore(current)?.comparable != true || unifiedProfileBenchmarkScore(previous)?.comparable != true -> "Both attempts need a complete qualified score."
    else -> null
}

private fun String?.recordedBenchmarkIdentity(): Boolean = !isNullOrBlank() && lowercase() !in setOf("unknown", "unreported", "not-recorded", "legacy")

/** A repeat is a new explicit request using the original manifest, never replay of an uncertain attempt. */
internal fun benchmarkRepeatPlanIssue(run: BenchmarkRun, batch: BenchmarkBatch?, currentConfigKey: String?): String? = when {
    run.effortTrial != null -> "Use Compare Instant–PRO to accept a fresh paired effort experiment. The saved comparison keeps its original observations."
    run.targetedRetestOfRunId != null -> "This targeted diagnostic is not a full repeat. Select the original Standard result or run Full qualification."
    run.mode != BenchmarkMode.STANDARD || !run.finished -> "Finish this Standard benchmark before repeating it."
    batch == null || batch.id != run.batchId || batch.mode != run.mode || batch.items.singleOrNull { it.runId == run.id }?.profile?.uid != run.profileUid -> "The original saved plan is unavailable. Start a new benchmark."
    batch.engineeringPlan != null || batch.audit != null || batch.items.any { it.auditModelBinding != null } -> "Repeat this experiment from its original controls."
    run.configKey.isBlank() || run.configKey != currentConfigKey || batch.items.single { it.runId == run.id }.configKey != run.configKey -> "The profile settings changed or the saved configuration does not match. Start a new benchmark for the current configuration."
    run.executionPolicy == null || batch.executionPolicy != run.executionPolicy -> "The original request policy is unavailable."
    batch.suiteVersion != BenchmarkSuiteRegistry.VERSION || run.suiteVersion != batch.suiteVersion -> "The saved suite is older. Run the current suite instead."
    batch.caseManifest == null || run.caseManifest == null || BenchmarkWorkloadPlanner.adapt(batch.caseManifest, run.fixtureContextTokens, if (batch.suiteVersion >= 8) 1280 else 1024) != run.caseManifest || batch.fixtureRotationSeed == null || batch.fixtureRotationSeed != run.fixtureRotationSeed -> "The complete matching frozen plan is unavailable."
    else -> batch.replayManifestIssue()
}
