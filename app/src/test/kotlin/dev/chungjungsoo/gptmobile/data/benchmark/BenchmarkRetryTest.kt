package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.audit.AppAuditModelBenchmarkBinding
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkRetryTest {
    private val policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1
    private val profile = PlatformV2(uid = "profile", name = "Profile", model = "model")
    private val failure = BenchmarkFailure("HTTP_400", "provider_request", "Invalid schema: object schema missing properties.")

    private fun saved() = BenchmarkBatch(
        "old-batch", BenchmarkMode.STANDARD, 1,
        listOf(BenchmarkQueueItem(0, profile, "old-run", "old-config", BenchmarkQueueState.FAILED, 2, 3, failure, "json", 0, resumeCommittedCases = true)),
        state = BenchmarkBatchState.COMPLETED_WITH_FAILURES,
        suiteVersion = 14,
        endedAt = 3,
        fixtureRotationSeed = 17,
        caseManifest = benchmarkSuiteForVersion(14, BenchmarkMode.STANDARD, 17),
        executionPolicy = policy,
        redactedEndpointProfileUids = setOf(profile.uid)
    )

    @Test fun currentSuiteCreatesNewLinkedExperimentWithoutRewritingTheFailedManifest() {
        val previous = saved()
        val oldManifest = previous.caseManifest
        val eligible = previous.items.map { it.copy(profile = profile.copy(model = "current-model"), configKey = "current-config") }
        val ids = listOf("new-batch", "new-run").iterator()
        val next = benchmarkRetryBatch(previous, eligible, 100, "current-environment", policy, currentSuite = true, newId = ids::next)

        assertEquals(BenchmarkSuiteRegistry.VERSION, next.suiteVersion)
        assertEquals("new-batch", next.id)
        assertEquals("old-batch", next.retryOfBatchId)
        assertEquals(100L, next.createdAt)
        assertEquals(BenchmarkBatchState.QUEUED, next.state)
        assertEquals(BenchmarkSuiteRegistry.cases(BenchmarkMode.STANDARD, 17), next.caseManifest)
        assertNotEquals(oldManifest, next.caseManifest)
        assertNull(next.replayManifestIssue())
        assertEquals(14, previous.suiteVersion)
        assertEquals(oldManifest, previous.caseManifest)
        assertEquals("{\"type\":\"object\"}", previous.caseManifest!!.single { it.id == "json" }.responseSchemaJson)
        assertEquals(failure, previous.items.single().failure)
        val item = next.items.single()
        assertEquals("new-run", item.runId)
        assertEquals("old-run", item.retryOfRunId)
        assertEquals("current-model", item.profile.model)
        assertEquals("current-config", item.configKey)
        assertEquals(BenchmarkQueueState.QUEUED, item.state)
        assertNull(item.failure)
        assertNull(item.startedAt)
        assertNull(item.endedAt)
        assertNull(item.activeCaseId)
        assertFalse(item.resumeCommittedCases)
        assertTrue(next.redactedEndpointProfileUids.isEmpty())
    }

    @Test fun profileRepairCannotIncludeOtherFailuresIgnoreCooldownOrGuessDuplicateIdentity() {
        val original = saved()
        val other = original.items.single().copy(ordinal = 1, runId = "other-run", profile = profile.copy(uid = "other"))
        val batch = original.copy(items = original.items + other)
        assertEquals(listOf("old-run"), batch.retryCandidates(100, "old-run").map { it.runId })
        assertEquals(listOf("old-run", "other-run"), batch.retryCandidates(100).map { it.runId })
        assertTrue(batch.retryCandidates(100, "missing-run").isEmpty())
        assertTrue(batch.copy(items = batch.items + original.items).retryCandidates(100, "old-run").isEmpty())
        val cooling = batch.copy(items = batch.items.map { if (it.runId == "old-run") it.copy(failure = failure.copy(nextEligibleAt = 200)) else it })
        assertTrue(cooling.retryCandidates(100, "old-run").isEmpty())
        assertEquals(listOf("old-run"), cooling.retryCandidates(200, "old-run").map { it.runId })
    }

    @Test fun invalidSavedSchemaCannotBeReplayedAsAnExactRetest() {
        val previous = saved()
        assertTrue(previous.replayManifestIssue()!!.startsWith("FIXTURE_INVALID"))
        val result = runCatching { benchmarkRetryBatch(previous, previous.items, 100, "environment", policy) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("FIXTURE_INVALID"))
        assertEquals(BenchmarkBatchState.COMPLETED_WITH_FAILURES, previous.state)
    }

    @Test fun missingFrozenManifestStillChecksTheSavedVersionBeforeReplay() {
        val previous = saved().copy(caseManifest = null)
        assertTrue(previous.replayManifestIssue()!!.startsWith("FIXTURE_INVALID"))
        assertNull(benchmarkRetryBatch(previous, previous.items, 100, "environment", policy, currentSuite = true).replayManifestIssue())
    }

    @Test fun validSavedRetestPreservesItsManifestVersionAndRotation() {
        val previous = saved().copy(caseManifest = listOf(BenchmarkCase("text", "Text", "task", "Reply READY", "READY")))
        val next = benchmarkRetryBatch(previous, previous.items, 100, "environment", policy)
        assertEquals(previous.suiteVersion, next.suiteVersion)
        assertEquals(previous.caseManifest, next.caseManifest)
        assertEquals(previous.fixtureRotationSeed, next.fixtureRotationSeed)
        assertNotEquals(previous.id, next.id)
        assertNotEquals(previous.items.single().runId, next.items.single().runId)
        assertEquals(previous.items.single().runId, next.items.single().retryOfRunId)
        assertFalse(next.items.single().resumeCommittedCases)
    }

    @Test fun boundAuditCannotSilentlyAcceptANewSuite() {
        val previous = saved()
        val binding = AppAuditModelBenchmarkBinding("audit", "entry", "run-binding", "qualification", profile.uid, "profile-hash", "revision")
        val bound = previous.copy(items = previous.items.map { it.copy(auditModelBinding = binding) })
        assertFalse(bound.supportsCurrentSuiteRetry())
        assertTrue(runCatching { benchmarkRetryBatch(bound, bound.items, 100, "environment", policy, currentSuite = true) }.isFailure)
        assertFalse(previous.copy(mode = BenchmarkMode.GITHUB_INTEGRATION).supportsCurrentSuiteRetry())
        assertFalse(previous.copy(mode = BenchmarkMode.DELEGATION).supportsCurrentSuiteRetry())
    }

    private fun blockedSource(): Pair<BenchmarkRun, BenchmarkBatch> {
        val manifest = BenchmarkSuiteRegistry.cases(BenchmarkMode.STANDARD, 17)
        val cause = requireNotNull(benchmarkOutputBudgetFailure("length", 0, 880, 880))
        val cutoff = BenchmarkSample(
            "readiness-visible-answer-0", "Visible answer", "speed", BenchmarkOutcome.PARTIAL,
            outputTokens = 880, reasoningTokens = 880, reasoningTokenConfidence = "final_reported",
            finishReason = "length", failureCategory = cause.code, failure = cause, terminalReceived = true,
            requestDispatched = true, requestAdmitted = true, providerHttpStatus = 200, cleanupReceipt = "not_required"
        )
        val readiness = BenchmarkReadinessReceipt(
            1,
            2,
            listOf(
                BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED),
                BenchmarkReadinessCheck("initialization", BenchmarkReadinessStatus.PASSED),
                BenchmarkReadinessCheck(BENCHMARK_VISIBLE_READINESS, BenchmarkReadinessStatus.FAILED, sample = cutoff)
            ),
            setOf("configuration", "initialization", BENCHMARK_VISIBLE_READINESS),
            policy,
            policy = "benchmark-readiness-scoped-v1",
            scopedBlockedCheckIds = setOf(BENCHMARK_VISIBLE_READINESS)
        )
        assertTrue(readiness.independentCasesReady)
        val remote = profile.copy(compatibleType = ClientType.OPENROUTER)
        val previous = saved().copy(
            suiteVersion = BenchmarkSuiteRegistry.VERSION,
            caseManifest = manifest,
            items = saved().items.map { it.copy(profile = remote, resumeCommittedCases = false) },
            redactedEndpointProfileUids = emptySet()
        )
        val source = BenchmarkRun(
            "old-run", remote.uid, remote.name, remote.compatibleType.name, remote.model, "old-config",
            false, BenchmarkMode.STANDARD, 1,
            samples = manifest.map { fixture ->
                benchmarkReadinessDisposition(fixture, readiness) ?: BenchmarkSample(fixture.id, fixture.label, fixture.category, BenchmarkOutcome.PASSED)
            },
            suiteVersion = BenchmarkSuiteRegistry.VERSION, batchId = previous.id,
            caseManifest = manifest, fixtureRotationSeed = 17, executionPolicy = policy, readiness = readiness
        )
        return source to previous
    }

    @Test fun targetedRetestUsesNewIdentitiesAndOnlyPositivelyUnstartedWorkloads() {
        val (source, previous) = blockedSource()
        val selected = benchmarkBlockedWorkloadCases(source)
        assertTrue(selected.isNotEmpty())
        assertEquals(source.caseManifest!!.filter { it.category == "speed" }, selected)
        val ids = listOf("targeted-batch", "targeted-run").iterator()
        val remote = previous.items.single().profile.copy(model = "current-model")
        val next = benchmarkTargetedRetestBatch(source, previous, remote, 100, "environment", ids::next)
        assertEquals(source.id, next.targetedRetestOfRunId)
        assertEquals(previous.id, next.retryOfBatchId)
        assertEquals("targeted-run", next.items.single().runId)
        assertEquals(source.id, next.items.single().retryOfRunId)
        assertEquals(selected, next.caseManifest)
        assertEquals(BenchmarkSetupMode.FULL_QUALIFICATION, next.setupMode)
        assertTrue(benchmarkTargetedRetestMatches(next, source, remote))
        assertFalse(next.supportsCurrentSuiteRetry())
        assertFalse(benchmarkTargetedRetestMatches(next.copy(caseManifest = source.caseManifest), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(setupMode = BenchmarkSetupMode.QUICK_RETEST), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next, source, remote.copy(uid = "other")))
        assertEquals(source.caseManifest, previous.caseManifest)
    }

    @Test fun warmupCutoffRequiresARetiredRequestAndItsUndispatchedDependent() {
        val (blocked, _) = blockedSource()
        val manifest = requireNotNull(blocked.caseManifest)
        val warm = manifest.single { it.warmup && it.category == "speed" }
        val scored = manifest.single { warm.id in it.dependsOn }
        val failure = requireNotNull(benchmarkOutputBudgetFailure("max_tokens", 0, 880, 880)).copy(eventId = "warmup:failure")
        val cutoff = BenchmarkSample(
            warm.id, warm.label, warm.category, BenchmarkOutcome.PARTIAL,
            workload = warm.workload, warmup = true, fixtureContentHash = warm.contentHash, validatorVersion = warm.validatorVersion,
            failureCategory = failure.code, failure = failure, finishReason = "max_tokens", requestAdmitted = true,
            requestDispatched = true, terminalReceived = true, providerHttpStatus = 200, cleanupReceipt = "not_required",
            attemptId = "warmup-attempt", physicalRequestIds = listOf("warmup-physical"), estimatedTokens = false,
            effectiveRequestOutputTokens = 880, outputBudgetPolicy = BENCHMARK_VISIBLE_ANSWER_POLICY,
            outputTokens = 880, reasoningTokens = 880, outputTokenConfidence = "final_reported", reasoningTokenConfidence = "final_reported",
            rounds = listOf(
                BenchmarkRoundMetrics(
                    0, 20, 880, false, "max_tokens", true, outputTokenConfidence = "final_reported",
                    reasoningTokens = 880, reasoningTokenConfidence = "final_reported"
                )
            )
        )
        val skip = requireNotNull(benchmarkUnmetDependency(scored, listOf(cutoff)))
        val budget = BenchmarkOutputBudgetDecision(BENCHMARK_VISIBLE_ANSWER_POLICY, "speed", 880, 880, 0, 2048, "route", "initial")
        val readiness = requireNotNull(blocked.readiness).let { receipt ->
            receipt.copy(
                checks = receipt.checks.map { it.copy(status = BenchmarkReadinessStatus.PASSED, sample = null) },
                scopedBlockedCheckIds = emptySet(),
                outputBudgets = mapOf("speed" to budget)
            )
        }
        val samples = blocked.samples.filter { it.testId !in setOf(warm.id, scored.id) }
        val source = blocked.copy(samples = samples + cutoff + skip, readiness = readiness, appCommit = "b".repeat(40), installedApkSetSha256 = "a".repeat(64))
        assertEquals(listOf(warm, scored), benchmarkBlockedWorkloadCases(source))
        val current = source.copy(targetedRetestOfRunId = source.id, samples = emptyList(), caseManifest = listOf(warm, scored))
        val calibrated = benchmarkWarmupRetestBudget(source, current, budget)
        assertEquals(2048, calibrated.outputTokens)
        assertEquals(cutoff.attemptId, calibrated.sourceProbeId)
        assertEquals(budget, benchmarkWarmupRetestBudget(source, current.copy(configKey = "changed"), budget))
        assertEquals(budget, benchmarkWarmupRetestBudget(source, current.copy(installedApkSetSha256 = null), budget))
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(samples = samples + cutoff + skip.copy(requestDispatched = true))).isEmpty())
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(samples = samples + cutoff + skip.copy(causedByEventId = "foreign"))).isEmpty())
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(samples = samples + cutoff.copy(terminalReceived = false) + skip)).isEmpty())
        val duplicate = samples.first().copy(physicalRequestIds = cutoff.physicalRequestIds)
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(samples = samples.drop(1) + duplicate + cutoff + skip)).isEmpty())
    }

    @Test fun targetedRetestRejectsReusedIdentitiesAndForeignLineageAtAdmission() {
        val (source, previous) = blockedSource()
        val remote = previous.items.single().profile
        val next = benchmarkTargetedRetestBatch(source, previous, remote, 100, "environment")
        val item = next.items.single()
        assertTrue(benchmarkTargetedRetestMatches(next, source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(id = previous.id), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(retryOfBatchId = "foreign"), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(retryOfBatchId = null), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(items = listOf(item.copy(runId = source.id))), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(items = listOf(item.copy(runId = ""))), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(items = listOf(item.copy(retryOfRunId = "foreign"))), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(items = listOf(item.copy(retryOfRunId = null))), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(delegationReviewer = remote), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(delegationPlan = BenchmarkMode.QUICK), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next.copy(paired = true), source, remote))
        assertFalse(benchmarkTargetedRetestMatches(next, source.copy(batchId = null), remote))
        assertTrue(runCatching { benchmarkTargetedRetestBatch(source, previous, remote, 100, "environment") { source.id } }.isFailure)
    }

    @Test fun targetedSelectionRejectsUncertainAttemptsDuplicateEvidenceAndModifiedManifest() {
        val (source, _) = blockedSource()
        val uncertain = source.copy(
            samples = source.samples.map {
                if (it.failureCategory == "SKIPPED_CAPABILITY_READINESS") it.copy(requestDispatched = true) else it
            }
        )
        assertTrue(benchmarkBlockedWorkloadCases(uncertain).isEmpty())
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(samples = source.samples + source.samples.first())).isEmpty())
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(caseManifest = source.caseManifest!!.dropLast(1))).isEmpty())
        assertTrue(benchmarkBlockedWorkloadCases(source.copy(targetedRetestOfRunId = "another")).isEmpty())
    }

    @Test fun targetedRetestCannotBecomeAFullScoreOrAComparisonPopulation() {
        val (source, _) = blockedSource()
        val diagnostic = source.copy(id = "targeted", targetedRetestOfRunId = source.id, measurementVersion = 4)
        assertEquals("TARGETED_WORKLOAD_RETEST_NOT_RANKED", benchmarkReadinessExclusion(diagnostic))
        assertTrue(unifiedProfileBenchmarkScore(diagnostic)!!.comparisonBlockers!!.contains("TARGETED_WORKLOAD_RETEST_NOT_RANKED"))
        assertFalse(unifiedProfileBenchmarkScore(diagnostic)!!.comparable)
        assertTrue(DynamicScoreEngine.snapshot(listOf(diagnostic), 0, 2).rows.isEmpty())
    }
}
