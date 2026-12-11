package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.localruntime.GenerationConfigReceipt
import dev.chungjungsoo.gptmobile.data.localruntime.RuntimeExecutionReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic redacted shapes from the December 5 snapshots; no account or provider calls. */
class BenchmarkMetricsReplayTest {
    private fun assessment() = BenchmarkToolAssessment(null, null, null, null, null, null, null, null, 0, 0, 0)
    private fun sample(id: String, outcome: BenchmarkOutcome = BenchmarkOutcome.PASSED, visible: Boolean = true) = BenchmarkSample(
        id, id, "tools", outcome, 100, firstTextMs = 20, outputTokens = 10, inputTokens = 20,
        outputCharacters = if (visible) 4 else 0, preview = if (visible) "CODE" else "",
        attemptId = "attempt-$id", requestDispatched = true, terminalReceived = true,
        rounds = listOf(BenchmarkRoundMetrics(1, 20, 10, false, "stop", true)),
        inputTokenConfidence = "final_reported", outputTokenConfidence = "final_reported"
    )

    private fun run(samples: List<BenchmarkSample>, id: String = "run") = BenchmarkRun(
        id, "profile", "Profile", "OPENROUTER", "alias-latest", "configured-route", false, BenchmarkMode.GITHUB_INTEGRATION, 1,
        samples = samples, suiteVersion = 15, measurementVersion = 4, scoringVersion = 6,
        plannedTrials = samples.size, appCommit = "source-a", endedAt = 10,
        executionPolicy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1,
        caseManifest = samples.map { BenchmarkCase(it.testId, it.label, it.category, "Return the fixture code", "CODE") }
    )

    @Test fun plannedSuccessCannotBecomeConditionalQualityOrDoubleCountAnOverlappingSnapshot() {
        val passing = (0 until 112).map { sample("pass-$it") }
        val wrong = (0 until 9).map { sample("wrong-$it", BenchmarkOutcome.FAILED) }
        val exhausted = listOf(sample("no-progress", BenchmarkOutcome.FAILED, false))
        val errors = (0 until 6).map { sample("error-$it", BenchmarkOutcome.ERROR, false) }
        val run = run(passing + wrong + exhausted + errors)
        val metrics = benchmarkMetricResults(listOf(run, run))
        assertEquals("planned_task_success", metrics.first().id)
        val planned = metrics.single { it.id == "planned_task_success" }
        val conditional = metrics.single { it.id == "answer_correctness" }
        assertEquals(112, planned.numerator)
        assertEquals(128, planned.denominator)
        assertEquals(87.5, requireNotNull(planned.value), 0.00001)
        assertEquals(121, conditional.denominator)
        assertEquals(112.0 / 121 * 100, requireNotNull(conditional.value), 0.00001)
        assertEquals(listOf("run"), planned.sourceRunIds)
        val outcome = benchmarkOutcomeSummary(run)
        assertEquals(planned.value, outcome.plannedSuccessPercent)
        assertEquals(128, outcome.executed)
        assertEquals(128, outcome.workflowUnknown)
        assertFalse(DynamicScoreEngine.snapshot(listOf(run), 1, 2).rows.any { it.verified || it.overall != null })
        val stopped = benchmarkMetricResults(listOf(run.copy(stoppedReason = "output budget exhausted"))).first()
        assertNull(stopped.value)
        assertEquals(112, stopped.numerator)
        assertEquals(128, stopped.denominator)
    }

    @Test fun independentOutcomeMetricsDoNotAlterHistoricalStrictQualityOrCountDuplicates() {
        val recovered = sample("recovered", BenchmarkOutcome.FAILED).copy(
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = assessment().copy(workflowCompleted = true, strictContractPassed = false)
        )
        val wrong = sample("wrong", BenchmarkOutcome.FAILED).copy(
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = false, formatCompliant = false, protocolCompliant = true),
            toolAssessment = assessment().copy(workflowCompleted = true)
        )
        val unknown = sample("unknown", BenchmarkOutcome.FAILED)
        val duplicate = sample("ambiguous").copy(validation = BenchmarkValidationResult("benchmark-validator-v8", true, factualCorrect = true))
        val samples = listOf(recovered, wrong, unknown, duplicate, duplicate)
        val metrics = benchmarkMetricResults(listOf(run(samples))).associateBy { it.id }
        val factual = metrics.getValue("validator_factual_value_match")
        val workflow = metrics.getValue("verified_workflow_answer_delivery")
        assertEquals(1, factual.numerator)
        assertEquals(2, factual.denominator)
        assertEquals(1, workflow.numerator)
        assertEquals(2, workflow.denominator)
        assertEquals(2, metrics.getValue("answer_correctness").numerator)
        assertEquals(5, metrics.getValue("answer_correctness").denominator)
        assertEquals(1, benchmarkIndependentOutcomeEvidence(samples).duplicateCaseIdentities)
    }

    @Test fun independentOutcomeEvidenceExcludesCrossCaseExecutionOverlapsWithoutChangingStrictGrades() {
        val a = sample("a").copy(
            logicalRequestId = "logical-a",
            physicalRequestIds = listOf("physical-a"),
            validation = BenchmarkValidationResult("benchmark-validator-v8", true, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = assessment().copy(workflowCompleted = true)
        )
        val b = a.copy(
            testId = "b",
            attemptId = "attempt-b",
            logicalRequestId = "logical-b",
            physicalRequestIds = listOf("physical-b")
        )
        val c = a.copy(
            testId = "c",
            attemptId = "attempt-c",
            logicalRequestId = "logical-c",
            physicalRequestIds = listOf("physical-c")
        )
        val valid = benchmarkOutcomeSummary(run(listOf(a, b, c)))
        assertEquals(3, valid.independentEvidence?.verifiedWorkflowAnswerDelivered)
        assertEquals(0, valid.independentEvidence?.overlappingExecutionCases)
        val overlaps = listOf(
            b.copy(attemptId = a.attemptId),
            b.copy(logicalRequestId = a.logicalRequestId),
            b.copy(physicalRequestIds = a.physicalRequestIds + "physical-b")
        )
        for (overlap in overlaps) {
            val original = run(listOf(a, overlap, c))
            val result = benchmarkOutcomeSummary(original)
            assertEquals(3, result.strictPassed)
            assertEquals(1, result.independentEvidence?.verifiedWorkflowAnswerDelivered)
            assertEquals(1, result.independentEvidence?.factualValueMatched)
            assertEquals(2, result.independentEvidence?.overlappingExecutionCases)
            assertEquals(listOf(c), benchmarkIndependentTerminalCases(original.samples))
            val metrics = benchmarkMetricResults(listOf(original)).associateBy { it.id }
            assertEquals(1, metrics.getValue("verified_workflow_answer_delivery").denominator)
            assertEquals(3, metrics.getValue("answer_correctness").numerator)
        }
        val warmup = b.copy(warmup = true, physicalRequestIds = a.physicalRequestIds)
        assertEquals(listOf(c), benchmarkIndependentTerminalCases(listOf(a, warmup, c)))
        val legacy = a.copy(attemptId = null, logicalRequestId = null, physicalRequestIds = emptyList())
        assertEquals(2, benchmarkIndependentTerminalCases(listOf(legacy, legacy.copy(testId = "legacy-b"))).size)
    }

    @Test fun correctedArgumentAndDistractorDoNotEraseStrictFailureOrFabricateHistoricalRecovery() {
        val recovered = sample("corrected-argument", BenchmarkOutcome.FAILED).copy(
            toolAssessment = assessment().copy(
                workflowCompleted = true,
                strictContractPassed = false,
                firstPassWorkflowCompleted = false,
                recoveredWorkflowCompleted = true,
                recoveryAdditionalRounds = 1,
                recoveryInputTokens = 24,
                recoveryOutputTokens = 7,
                recoveryElapsedMs = 60
            )
        )
        val distractor = sample("distractor", BenchmarkOutcome.FAILED).copy(
            toolAssessment = assessment().copy(workflowCompleted = true, strictContractPassed = false, firstPassWorkflowCompleted = false, recoveredWorkflowCompleted = false)
        )
        val historical = sample("lost-ack", BenchmarkOutcome.ERROR, false)
        val summary = benchmarkOutcomeSummary(run(listOf(recovered, distractor, historical)))
        assertEquals(0, summary.strictPassed)
        assertEquals(2, summary.workflowCompleted)
        assertEquals(0, summary.firstPassWorkflowCompleted)
        assertEquals(1, summary.recoveredWorkflowCompleted)
        assertEquals(1, summary.workflowUnknown)
        assertEquals(24L, summary.recoveryInputTokens)
        assertEquals(7L, summary.recoveryOutputTokens)
        assertEquals(60L, summary.recoveryElapsedMs)
    }

    @Test fun recoveryTotalsRejectOverflowNegativeAndConflictingReceiptsWithoutChangingStrictGrades() {
        val a = sample("a", BenchmarkOutcome.FAILED).copy(
            toolAssessment = assessment().copy(
                recoveryAdditionalRounds = 1,
                recoveryInputTokens = 12,
                recoveryOutputTokens = 4,
                recoveryElapsedMs = 50
            )
        )
        val b = a.copy(testId = "b", attemptId = "attempt-b")
        fun summary(vararg values: BenchmarkSample) = benchmarkOutcomeSummary(run(values.toList()))
        val valid = summary(a, b)
        assertEquals(2, valid.recoveryAdditionalRounds)
        assertEquals(24L, valid.recoveryInputTokens)
        assertEquals(8L, valid.recoveryOutputTokens)
        assertEquals(100L, valid.recoveryElapsedMs)
        assertEquals(0, valid.strictPassed)
        val invalid = b.copy(
            toolAssessment = b.toolAssessment?.copy(
                recoveryAdditionalRounds = Int.MAX_VALUE,
                recoveryInputTokens = -1,
                recoveryElapsedMs = Long.MAX_VALUE
            )
        )
        val overflow = summary(a, invalid)
        assertNull(overflow.recoveryAdditionalRounds)
        assertNull(overflow.recoveryInputTokens)
        assertNull(overflow.recoveryElapsedMs)
        assertEquals(8L, overflow.recoveryOutputTokens)
        val partial = b.copy(toolAssessment = assessment().copy(recoveryInputTokens = 3))
        assertEquals(15L, summary(a, partial).recoveryInputTokens)
        assertNull(summary(a, partial).recoveryElapsedMs)
        assertEquals(50L, summary(a, a).recoveryElapsedMs)
        val conflict = summary(a, a.copy(toolAssessment = a.toolAssessment?.copy(recoveryElapsedMs = 51)))
        assertNull(conflict.recoveryElapsedMs)
        assertNull(conflict.recoveryInputTokens)
        assertEquals(0, conflict.strictPassed)
    }

    @Test fun distinctRecoveryCasesCannotReuseAnExecutionIdentity() {
        val a = sample("a", BenchmarkOutcome.FAILED).copy(
            logicalRequestId = "logical-a",
            physicalRequestIds = listOf("physical-a"),
            toolAssessment = assessment().copy(
                recoveryAdditionalRounds = 1,
                recoveryInputTokens = 12,
                recoveryOutputTokens = 4,
                recoveryElapsedMs = 50
            )
        )
        val b = a.copy(
            testId = "b",
            attemptId = "attempt-b",
            logicalRequestId = "logical-b",
            physicalRequestIds = listOf("physical-b")
        )
        fun summary(vararg values: BenchmarkSample) = benchmarkOutcomeSummary(run(values.toList()))
        assertEquals(24L, summary(a, b).recoveryInputTokens)
        assertEquals(24L, summary(a, a, b).recoveryInputTokens)
        val overlaps = listOf(
            b.copy(attemptId = a.attemptId),
            b.copy(logicalRequestId = a.logicalRequestId),
            b.copy(physicalRequestIds = a.physicalRequestIds + "physical-b")
        )
        for (overlap in overlaps) {
            val result = summary(a, overlap)
            assertNull(result.recoveryAdditionalRounds)
            assertNull(result.recoveryInputTokens)
            assertNull(result.recoveryOutputTokens)
            assertNull(result.recoveryElapsedMs)
            assertEquals(0, result.strictPassed)
            assertEquals(2, result.recorded)
        }
        val legacy = a.copy(attemptId = null, logicalRequestId = null, physicalRequestIds = emptyList())
        assertEquals(24L, summary(legacy, legacy.copy(testId = "legacy-b")).recoveryInputTokens)
    }

    @Test fun independentRepairSuccessRequiresConsistentDispatchedTerminalEvidence() {
        val repair = BenchmarkFinalRepairReceipt(
            kind = "FORMAT", outcome = "PASSED", sourceAnswerHash = "source", answer = "repaired",
            answerHash = "repaired-hash", durationMs = 20, inputTokens = 10, outputTokens = 2,
            reasoningTokens = null, terminalReceived = true, finishReason = "stop",
            validation = BenchmarkValidationResult("benchmark-validator-v8", true), requestDispatched = true
        )
        val assisted = BenchmarkAssistedOutcome(
            verifiedWorkflow = true,
            deliveredAnswerMatches = false,
            correctedFormat = false,
            taskValidationPassed = true,
            repair = repair
        )
        val original = sample("repair", BenchmarkOutcome.FAILED).copy(assistedOutcome = assisted)
        fun summary(outcome: BenchmarkAssistedOutcome) =
            benchmarkOutcomeSummary(run(listOf(original.copy(assistedOutcome = outcome))))

        val valid = summary(assisted)
        assertEquals(1, valid.assistedDelivered)
        assertEquals(1, valid.independentEvidence?.successfulFinalRepairs)
        assertEquals("benchmark-independent-outcome-evidence-v4", valid.independentEvidence?.policy)
        assertEquals(0, valid.strictPassed)
        val invalid = listOf(
            assisted.copy(repair = repair.copy(outcome = "FAILED")),
            assisted.copy(repair = repair.copy(terminalReceived = false)),
            assisted.copy(repair = repair.copy(requestDispatched = false)),
            assisted.copy(repair = repair.copy(requestDispatched = null)),
            assisted.copy(taskValidationPassed = false),
            assisted.copy(taskValidationPassed = null),
            assisted.copy(repair = repair.copy(validation = BenchmarkValidationResult("benchmark-validator-v8", false)))
        )
        for (outcome in invalid) {
            val result = summary(outcome)
            assertEquals(0, result.assistedDelivered)
            assertEquals(0, result.independentEvidence?.successfulFinalRepairs)
            assertEquals(0, result.strictPassed)
        }
        val legacy = summary(assisted.copy(repair = repair.copy(validation = null)))
        assertEquals(1, legacy.assistedDelivered)
        assertEquals(0, legacy.independentEvidence?.successfulFinalRepairs)
    }

    @Test fun nativeCacheQualificationRequiresEveryGenerationAndNeverTrustsAStaleSummary() {
        fun generation(id: String, count: Long?, entered: Boolean = true) = RuntimeExecutionReceipt(
            runtimeRequestId = id,
            nativeGenerationId = id,
            nativeEntered = entered,
            configuration = GenerationConfigReceipt(
                generationId = id,
                nativeOperationId = null,
                engineInstanceId = null,
                requestedSampler = null,
                requestedOutputTokens = null,
                reusedPromptTokens = count,
                observedAtElapsedMs = 0
            )
        )
        val a = generation("a", 12)
        val b = generation("b", 34)
        val original = sample("cache").copy(runtimeExecutions = listOf(a, b), cacheRegime = "observed_cached_prefix", reportedCachedPromptTokens = 10)
        val variants = listOf(
            Triple(original, "observed_cached_prefix", "cached"),
            Triple(original.copy(runtimeExecutions = listOf(generation("a", 0), generation("b", 0))), "observed_uncached", "uncached"),
            Triple(original.copy(runtimeExecutions = listOf(generation("a", 0), b)), "mixed_observed_reuse", "mixed"),
            Triple(original.copy(runtimeExecutions = listOf(a, b.copy(configuration = null))), "unknown", "unknown"),
            Triple(original.copy(runtimeExecutions = listOf(a, generation("b", null))), "unknown", "unknown"),
            Triple(original.copy(runtimeExecutions = listOf(a, b.copy(nativeEntered = false))), "unknown", "unknown"),
            Triple(original.copy(runtimeExecutions = listOf(a, generation("b", -1))), "contradictory", "contradictory")
        )
        for ((row, observed, binding) in variants) {
            assertEquals(observed, benchmarkObservedCache(row))
            assertEquals(binding, benchmarkSampleObservedCache(row))
            assertEquals(binding, benchmarkComparisonBinding(run(listOf(row))).observedCacheRegime)
        }
        val incomplete = original.copy(runtimeExecutions = listOf(a, b.copy(configuration = null)))
        assertNotEquals(benchmarkComparisonBinding(run(listOf(original))).identity, benchmarkComparisonBinding(run(listOf(incomplete))).identity)
        assertEquals(BenchmarkOutcome.PASSED, incomplete.outcome)
    }

    @Test fun negativeRemoteCacheCountsAreNotCachedPrefixes() {
        val remote = sample("remote-cache")
        val variants = listOf(
            Triple(remote.copy(reportedCachedPromptTokens = -1), "contradictory", "contradictory"),
            Triple(remote.copy(reportedCachedPromptTokens = 0), "provider_reported_uncached", "uncached"),
            Triple(remote.copy(reportedCachedPromptTokens = 10), "provider_reported_cached_prefix", "cached"),
            Triple(remote, "unknown", "unknown")
        )
        for ((row, observed, binding) in variants) {
            assertEquals(observed, benchmarkObservedCache(row))
            assertEquals(binding, benchmarkSampleObservedCache(row))
        }
        val conflicting = remote.copy(
            rounds = listOf(
                remote.rounds.single().copy(
                    cacheObservations = listOf(
                        BenchmarkCacheObservation("invocation", 0, "FINAL"),
                        BenchmarkCacheObservation("invocation", 3, "FINAL")
                    )
                )
            )
        )
        assertEquals("contradictory", benchmarkSampleObservedCache(conflicting))
    }

    @Test fun cacheAndObservedModelChangesSplitNewCohortsWithoutRewritingHistoricalCohorts() {
        val baseSample = sample("cursor-order").copy(cacheRegime = "provider_reported_uncached", rounds = listOf(BenchmarkRoundMetrics(1, 20, 10, false, "stop", true, reportedModelIds = listOf("model-revision-a"), cacheObservations = listOf(BenchmarkCacheObservation("request", 0, "FINAL")))))
        val base = run(listOf(baseSample)).copy(suiteVersion = 16, cacheRegime = "provider_reported_uncached")
        val mixed = base.copy(samples = listOf(baseSample.copy(rounds = baseSample.rounds + baseSample.rounds.single().copy(round = 2, cacheObservations = listOf(BenchmarkCacheObservation("request-2", 512, "FINAL"))))))
        assertEquals("mixed", benchmarkComparisonBinding(mixed).observedCacheRegime)
        assertNotEquals(DynamicScoreEngine.cohort(base), DynamicScoreEngine.cohort(mixed))
        val shifted = base.copy(samples = listOf(baseSample.copy(rounds = listOf(baseSample.rounds.single().copy(reportedModelIds = listOf("model-revision-b"))))))
        assertNotEquals(DynamicScoreEngine.cohort(base), DynamicScoreEngine.cohort(shifted))
        assertNotEquals(DynamicScoreEngine.cohort(base), DynamicScoreEngine.cohort(base.copy(appCommit = "source-b")))
        assertTrue(benchmarkComparisonBinding(base).observedRoutes.isEmpty())
        assertEquals(1, benchmarkComparisonBinding(base).samplesWithoutObservedRoute)
        assertEquals(DynamicScoreEngine.cohort(base.copy(suiteVersion = 15)), DynamicScoreEngine.cohort(shifted.copy(suiteVersion = 15)))
    }

    @Test fun rawStarvedTimingDoesNotQualifyAndOneSampleCannotProveVariation() {
        val successful = sample("valid-speed").copy(category = "speed", firstTextMs = 100, lastTextMs = 1100, referenceDecodeTokens = 100, chunks = 2, timingEligible = true)
        val starved = successful.copy(testId = "reasoning-starvation", attemptId = "attempt-starved", outcome = BenchmarkOutcome.FAILED, referenceDecodeTokens = 200, finishReason = "length", timingEligible = false)
        val metrics = benchmarkMetricResults(listOf(run(listOf(successful, starved)))).associateBy { it.id }
        val qualified = metrics.getValue("reference_decode_rate")
        val raw = metrics.getValue("raw_reference_decode_rate")
        assertEquals(100.0, requireNotNull(qualified.value), 0.0)
        assertEquals(1, qualified.sampleCount)
        assertNull(qualified.standardDeviation)
        assertNull(qualified.p95)
        assertEquals(150.0, requireNotNull(raw.value), 0.0)
        assertEquals(2, raw.sampleCount)
        assertEquals(70.710678, requireNotNull(raw.standardDeviation), 0.00001)
        assertEquals(1, metrics.getValue("first_visible_text").sampleCount)
        assertEquals(2, metrics.getValue("raw_first_visible_text").sampleCount)
    }

    @Test fun repeatedQuestionBatchesDoNotInventIndependentTaskFamilies() {
        val manifest = benchmarkSuiteForVersion(15, BenchmarkMode.STANDARD, 0).filter { it.category == IntelligenceBenchmark.CATEGORY }
        val samples = manifest.map { test -> sample(test.id).copy(category = test.category, canonicalAnswer = test.expected, intelligenceSemantics = benchmarkIntelligenceEvidence(test, test.expected, true, test.fixtureSetVersion ?: 3)) }
        val first = run(samples, "first").copy(mode = BenchmarkMode.STANDARD, caseManifest = manifest)
        val repeated = first.copy(id = "repeat", startedAt = 2)
        val metric = benchmarkMetricResults(listOf(first, repeated)).single { it.id == "reasoning_fixture_accuracy" }
        assertEquals(48, metric.uniqueFixtureCount)
        assertEquals(48, metric.independentTaskFamilies)
        assertEquals(96, metric.denominator)
    }
}
