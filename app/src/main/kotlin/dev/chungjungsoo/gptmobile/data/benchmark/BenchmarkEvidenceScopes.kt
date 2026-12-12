package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.Serializable

/** Separate denominators: an assisted repair is additional work on a primary fixture. */
@Serializable
data class BenchmarkEvidenceScopes(
    val rawModelFixtureCases: Int,
    val assistedFixtureCases: Int,
    val assistedRepairAttempts: Int,
    val productionOrchestrationCases: Int,
    val verifiedProductionTasks: Int,
    val deviceExecutionProvenCases: Int,
    val unclassifiedCases: Int,
    val installedApkSetSha256: String?,
    val deviceQualification: String = "NOT_ESTABLISHED_BY_CASE_RECEIPTS",
    val releaseQualification: String = "NOT_ESTABLISHED_BY_FIXTURE_RESULTS",
    val policy: String = "benchmark-evidence-scopes-v1"
)

internal fun benchmarkEvidenceScopes(run: BenchmarkRun): BenchmarkEvidenceScopes {
    val samples = run.samples.filter { !it.warmup && !it.dispositionOnly && !it.isRunPreparationSample() && it.knownExecuted() }
    val fixtures = samples.filter { it.evidenceScope in setOf("SYNTHETIC_BENCHMARK", "OFFLINE_TOOL_CONTRACT", "OFFLINE_ENGINEERING_SIMULATION") }
    val plan = run.engineeringPlan
    val production = samples.filter { sample ->
        val test = run.caseManifest?.singleOrNull { it.id == sample.testId }
        plan != null &&
            test != null &&
            plan.lane in setOf(BenchmarkEngineeringLane.EXECUTABLE_CODING, BenchmarkEngineeringLane.LIVE_GITHUB) &&
            sample.evidenceScope == plan.lane.evidenceClass &&
            sample.engineeringVerification?.boundTo(plan, test) == true
    }
    val raw = if (run.executionPolicy == BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1) fixtures.size else 0
    val assisted = if (run.executionPolicy == BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1) fixtures.size else 0
    return BenchmarkEvidenceScopes(
        raw,
        assisted,
        samples.count { it.assistedOutcome?.repair != null },
        production.size,
        production.count { sample ->
            val test = requireNotNull(run.caseManifest?.singleOrNull { it.id == sample.testId })
            sample.engineeringVerification?.taskComplete(requireNotNull(plan), test) == true
        },
        if (run.local) samples.count { benchmarkAcceleratorEvidence(run, it).status == "EXECUTION_PROVEN" } else 0,
        samples.size - raw - assisted - production.size,
        run.installedApkSetSha256?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
    )
}
