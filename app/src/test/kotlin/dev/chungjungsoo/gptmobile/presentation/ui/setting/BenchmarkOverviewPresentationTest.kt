package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatch
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkCase
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkExecutionPolicy
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkIntelligenceEvidence
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkIntelligenceFixtures
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkQueueItem
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessCheck
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkReadinessStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSemanticStatus
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSuiteRegistry
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkToolAssessment
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkValidationResult
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkWorkloadPlanner
import dev.chungjungsoo.gptmobile.data.benchmark.GitHubEngineeringBenchmarkSuite
import dev.chungjungsoo.gptmobile.data.benchmark.UnifiedProfileBenchmarkSuite
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkRetryBatch
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.localruntime.EngineLoadReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.GenerationConfigReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.LocalEngineSpec
import dev.chungjungsoo.gptmobile.data.localruntime.LocalRuntimeState
import dev.chungjungsoo.gptmobile.data.localruntime.LocalSamplerConfig
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import dev.chungjungsoo.gptmobile.data.model.LocalRuntimeBackend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkOverviewPresentationTest {
    private val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val plan = UnifiedProfileBenchmarkSuite.cases(0)

    private fun sample(test: BenchmarkCase): BenchmarkSample = BenchmarkSample(
        test.id, test.label, test.category, BenchmarkOutcome.PASSED,
        durationMs = 2_000, firstTextMs = 200, outputCharacters = 100, chunks = 2,
        warmup = test.warmup, workload = test.workload, validatorVersion = test.validatorVersion,
        fixtureContentHash = test.contentHash, requestDispatched = true, terminalReceived = true,
        physicalRequestIds = listOf("physical:${test.id}"),
        validation = BenchmarkValidationResult(test.validatorVersion, true),
        toolAssessment = if (test.category == "tools") BenchmarkToolAssessment(true, true, true, true, true, true, true, true, 4, 4, 0, workflowCompleted = true) else null,
        intelligenceSemantics = test.intelligenceQuestions.takeIf { it.isNotEmpty() }?.let { questions ->
            BenchmarkIntelligenceEvidence(
                BenchmarkSemanticStatus.GRADED, questions.size, questions.size, questions.size, true, true,
                questions.associate { it.id to true }, questions.associate { it.id to it.domain },
                questions.associate { it.id to it.contentDigest }, questions.associate { it.id to it.familyId },
                BenchmarkIntelligenceFixtures.VERSION
            )
        },
        evidenceScope = if (test.workload == GitHubEngineeringBenchmarkSuite.WORKLOAD) "OFFLINE_ENGINEERING_SIMULATION" else "SYNTHETIC_BENCHMARK"
    )

    private fun run(id: String = "run"): BenchmarkRun = BenchmarkRun(
        id, "profile", "Profile", "fixture", "model", "configuration", false, BenchmarkMode.STANDARD, 1_000,
        samples = plan.map(::sample), suiteVersion = BenchmarkSuiteRegistry.VERSION, plannedTrials = plan.size,
        endedAt = 61_000, caseManifest = plan, fixtureRotationSeed = 0, executionPolicy = policy,
        appCommit = "a".repeat(40), fixtureManifestHash = "manifest", fixtureExecutionPolicy = "isolated-fixture-v1", batchId = "batch"
    )

    private fun batch(run: BenchmarkRun): BenchmarkBatch = BenchmarkBatch(
        "batch",
        BenchmarkMode.STANDARD,
        1_000,
        listOf(BenchmarkQueueItem(0, PlatformV2(uid = "profile", name = "Profile"), run.id, run.configKey)),
        executionPolicy = policy,
        fixtureRotationSeed = 0,
        caseManifest = plan
    )

    @Test fun previewKeepsUnobservedTimeRequestsAndCostUnknown() {
        val empty = benchmarkPlanPreview("configuration", policy, emptyList())
        assertEquals(plan.size, empty.cases)
        assertTrue(empty.hasToolWorkflow)
        assertTrue(empty.schemaContracts > 0)
        assertNull(empty.previousElapsedMs)
        assertNull(empty.previousPhysicalRequests)
        assertNull(empty.previousCostMicros)
        val partial = run().copy(samples = emptyList(), finished = false)
        assertNull(benchmarkPlanPreview("configuration", policy, listOf(partial)).previousRunId)
        assertNull(benchmarkPlanPreview("different", policy, listOf(run())).previousRunId)
    }

    @Test fun historicalEstimateUsesOnlyCompleteMatchingEvidenceAndRetainsUnknownPrices() {
        val measured = run()
        val other = run("newer").copy(startedAt = 70_000, configKey = "different")
        val preview = benchmarkPlanPreview("configuration", policy, listOf(other, measured))
        assertEquals(measured.id, preview.previousRunId)
        assertEquals(60_000L, preview.previousElapsedMs)
        assertEquals(plan.size, preview.previousPhysicalRequests)
        assertNull(preview.previousCostMicros)
        assertNull(benchmarkPlanPreview("configuration", policy, listOf(measured.copy(resumedFromCheckpoint = true))).previousRunId)
    }

    @Test fun metadataPassNeverQualifiesUnmeasuredReadiness() {
        val receipt = BenchmarkReadinessReceipt(
            1,
            null,
            listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED), BenchmarkReadinessCheck("json", BenchmarkReadinessStatus.UNKNOWN)),
            setOf("configuration", "json")
        )
        val inspection = BenchmarkSetupInspection("profile", "configuration", policy, checking = false, receipt = receipt)
        assertTrue(inspection.configurationPassed)
        assertFalse(receipt.ready)
        assertFalse(inspection.copy(checking = true).configurationPassed)
        assertFalse(inspection.copy(receipt = receipt.copy(checks = emptyList())).configurationPassed)
        assertFalse(inspection.copy(receipt = receipt.copy(requiredCheckIds = setOf("configuration", "model_header"))).configurationPassed)
        assertFalse(inspection.copy(receipt = receipt.copy(checks = receipt.checks + BenchmarkReadinessCheck("model_header", BenchmarkReadinessStatus.FAILED))).configurationPassed)
        assertFalse(inspection.copy(failure = "Metadata unavailable").configurationPassed)
    }

    @Test fun comparisonRejectsChangedOrMissingIdentityAndUnqualifiedScores() {
        val first = run()
        val repeat = run("repeat")
        assertNull(benchmarkRepeatComparisonIssue(first, repeat))
        val incompatible = listOf(
            repeat.copy(fixtureRotationSeed = 1), repeat.copy(fixtureRotationSeed = null),
            repeat.copy(fixtureManifestHash = null), repeat.copy(fixtureExecutionPolicy = null),
            repeat.copy(appCommit = "b".repeat(40)), repeat.copy(appCommit = "unknown"),
            repeat.copy(configKey = "changed"), repeat.copy(executionPolicy = null),
            repeat.copy(samples = repeat.samples.drop(1)), repeat.copy(resumedFromCheckpoint = true)
        )
        incompatible.forEach { assertNotNull(benchmarkRepeatComparisonIssue(first, it)) }
        assertNotNull(benchmarkRepeatComparisonIssue(first, first))
        val local = first.copy(local = true, device = "phone", runtimeVersion = "runtime-v1", deviceBuild = null)
        assertNotNull(benchmarkRepeatComparisonIssue(local, local.copy(id = "local-repeat")))
    }

    @Test fun explicitRepeatUsesFrozenPlanWithNewLinkedIdentitiesAndAcceptsCanonicalContextAdaptation() {
        val original = run()
        val saved = batch(original)
        assertNull(benchmarkRepeatPlanIssue(original, saved, original.configKey))
        var sequence = 0
        val repeated = benchmarkRetryBatch(saved, saved.items, 90_000, "environment", policy, newId = { "repeat-${++sequence}" })
        assertEquals(saved.id, repeated.retryOfBatchId)
        assertEquals(original.id, repeated.items.single().retryOfRunId)
        assertTrue(repeated.id != saved.id)
        assertTrue(repeated.items.single().runId != original.id)
        assertEquals(saved.caseManifest, repeated.caseManifest)
        assertEquals(saved.fixtureRotationSeed, repeated.fixtureRotationSeed)
        val adapted = original.copy(local = true, fixtureContextTokens = 512, caseManifest = BenchmarkWorkloadPlanner.adapt(plan, 512, 1280))
        assertNull(benchmarkRepeatPlanIssue(adapted, saved, adapted.configKey))
    }

    @Test fun localRepeatRequiresObservedArtifactAndEffectiveSettingsForEveryCase() {
        val sampler = LocalSamplerConfig(40, 0.95f, 0f)
        val load = EngineLoadReceipt(
            "load", "artifact-v1", "runtime-v1", "CPU", "CPU", "engine",
            contextTokens = 2048, cpuThreads = 4, promptThreads = 4, batchTokens = 256, microBatchTokens = 128,
            actualOffloadLayers = 0, startedAtElapsedMs = 1, completedAtElapsedMs = 2, outcome = "loaded"
        )
        val config = GenerationConfigReceipt("generation", 1, "engine", sampler, 128, effectiveSampler = sampler, effectiveOutputTokens = 128, observedAtElapsedMs = 3)
        val execution = RuntimeExecutionReceipt(engineInstanceId = "engine", nativeEntered = true, nativeReturned = true, terminalKind = "eos", engineLoad = load, configuration = config)
        val engine = LocalEngineSpec("model.gguf", "CPU", 2048, cpuThreads = 4, ggufPromptThreads = 4)
        val snapshot = LocalRuntimeState(LocalRuntimeBackend.LLAMA_CPP, engine, engineLoadReceipt = load)
        val local = run().copy(
            local = true,
            device = "phone",
            deviceBuild = "device-build",
            runtimeVersion = "runtime-v1",
            runtimeSnapshot = snapshot,
            samples = run().samples.map { it.copy(runtimeExecutions = listOf(execution)) }
        )
        val repeat = local.copy(id = "local-repeat")
        assertNull(benchmarkRepeatComparisonIssue(local, repeat))
        fun withExecution(receipt: RuntimeExecutionReceipt) = repeat.copy(samples = repeat.samples.mapIndexed { index, sample -> if (index == 0) sample.copy(runtimeExecutions = listOf(receipt)) else sample })
        val mismatched = listOf(
            repeat.copy(runtimeSnapshot = null),
            repeat.copy(runtimeSnapshot = snapshot.copy(engineSpec = engine.copy(ggufBatchTokens = 512))),
            repeat.copy(runtimeSnapshot = snapshot.copy(engineLoadReceipt = load.copy(artifactDigest = "replacement-artifact"))),
            withExecution(execution.copy(engineLoad = load.copy(artifactDigest = "replacement-artifact"))),
            withExecution(execution.copy(engineLoad = load.copy(batchTokens = 512))),
            withExecution(execution.copy(engineLoad = load.copy(promptThreads = 8))),
            withExecution(execution.copy(engineLoad = load.copy(actualOffloadLayers = 4))),
            withExecution(execution.copy(engineLoad = load.copy(microBatchTokens = null))),
            withExecution(execution.copy(configuration = config.copy(effectiveSampler = null))),
            withExecution(execution.copy(configuration = config.copy(effectiveOutputTokens = 256))),
            withExecution(execution.copy(configuration = config.copy(engineInstanceId = "unrelated-engine"))),
            repeat.copy(samples = repeat.samples.mapIndexed { index, sample -> if (index == 0) sample.copy(runtimeExecutions = emptyList()) else sample })
        )
        mismatched.forEach { assertNotNull(benchmarkRepeatComparisonIssue(local, it)) }
    }

    @Test fun missingStaleOrAlteredPlansCannotBeRepeatedByGuessing() {
        val original = run()
        val saved = batch(original)
        assertNotNull(benchmarkRepeatPlanIssue(original, null, original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original, saved, "new configuration"))
        assertNotNull(benchmarkRepeatPlanIssue(original, saved.copy(caseManifest = null), original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original, saved.copy(mode = BenchmarkMode.FULL), original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original, saved.copy(items = saved.items.map { it.copy(configKey = "unrelated-config") }), original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original, saved.copy(items = saved.items + saved.items), original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original.copy(caseManifest = plan.drop(1)), saved, original.configKey))
        assertNotNull(benchmarkRepeatPlanIssue(original.copy(suiteVersion = 14), saved.copy(suiteVersion = 14), original.configKey))
    }
}
