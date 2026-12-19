package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkEngineeringComparisonTest {
    @Test fun duplicateOrUnfinishedExperimentRunsCannotQualifyAllInEffort() {
        val fixture = BenchmarkEngineeringTestFixtures(families = 1, repeats = 1)
        val runs = fixture.runs().map { run ->
            run.copy(
                samples = run.samples.map {
                    it.copy(
                        inputTokens = 10,
                        outputTokens = 20,
                        inputTokenConfidence = "final_reported",
                        outputTokenConfidence = "final_reported"
                    )
                }
            )
        }
        val items = runs.mapIndexed { index, run ->
            BenchmarkQueueItem(
                index,
                fixture.profiles[index],
                run.id,
                run.configKey,
                state = BenchmarkQueueState.COMPLETED
            )
        }
        val batch = BenchmarkBatch(
            fixture.plan.id,
            BenchmarkMode.GITHUB_INTEGRATION,
            1_000L,
            items,
            state = BenchmarkBatchState.COMPLETED,
            endedAt = 3_000L,
            engineeringPlan = fixture.plan
        )
        val valid = requireNotNull(benchmarkEngineeringExperimentEffort(batch, runs))
        assertTrue(valid.complete)
        assertEquals(2_000L, valid.wallElapsedMs)
        assertEquals(20L, valid.inputTokens)
        assertEquals(40L, valid.outputTokens)

        val duplicates = listOf(
            benchmarkEngineeringExperimentEffort(batch, runs + runs.first()),
            benchmarkEngineeringExperimentEffort(batch.copy(items = items + items.first()), runs)
        )
        duplicates.forEach { result ->
            val effort = requireNotNull(result)
            assertFalse(effort.complete)
            assertNull(effort.wallElapsedMs)
            assertNull(effort.inputTokens)
            assertNull(effort.outputTokens)
        }
        val unfinished = runs.map { it.copy(finished = false) }
        assertFalse(requireNotNull(benchmarkEngineeringExperimentEffort(batch, unfinished)).complete)
        assertFalse(requireNotNull(benchmarkEngineeringExperimentEffort(batch, runs.dropLast(1))).complete)
        assertFalse(requireNotNull(benchmarkEngineeringExperimentEffort(batch.copy(items = emptyList()), emptyList())).complete)
    }

    @Test fun engineeringMetricsRejectAmbiguousOrUnboundTrialReceipts() {
        val fixture = BenchmarkEngineeringTestFixtures(families = 1, repeats = 2)
        val runs = fixture.runs()
        val valid = benchmarkEngineeringMetricResults(runs)
        assertEquals(4, valid.first().denominator)
        assertEquals(2, valid.first().numerator)
        val original = runs.first()
        val invalid = listOf(
            runs + original,
            runs + original.copy(id = "different-run"),
            listOf(original.copy(samples = original.samples + original.samples.first())) + runs.drop(1),
            listOf(original.copy(appCommit = "c".repeat(40))) + runs.drop(1),
            listOf(original.copy(configKey = benchmarkHash("other settings"))) + runs.drop(1),
            listOf(original.copy(caseManifest = emptyList())) + runs.drop(1)
        )
        invalid.forEach { assertTrue(benchmarkEngineeringMetricResults(it).isEmpty()) }
        val repeatedRunIdentity = listOf(original.copy(id = runs.last().id)) + runs.drop(1)
        assertTrue(benchmarkEngineeringMetricResults(repeatedRunIdentity).isEmpty())
        assertEquals(BenchmarkEngineeringComparisonState.INCOMPARABLE, benchmarkEngineeringComparison(repeatedRunIdentity).state)
    }

    @Test fun engineeringMetricsSeparateInvalidTimingAndNonExecutionFromObservedTaskEffort() {
        val fixture = BenchmarkEngineeringTestFixtures(families = 2, repeats = 1)
        val runs = fixture.runs()
        val observations = listOf(
            runs[0].samples[0].copy(endToEndDurationMs = -1),
            runs[0].samples[1].copy(endToEndDurationMs = 0),
            runs[1].samples[0].copy(warmup = true),
            runs[1].samples[1].copy(dispositionOnly = true)
        )
        val metrics = benchmarkEngineeringMetricResults(
            listOf(runs[0].copy(samples = observations.take(2)), runs[1].copy(samples = observations.drop(2)))
        )
        assertEquals(2, metrics.first().denominator)
        assertEquals(2, metrics.first().numerator)
        val duration = metrics.last()
        assertEquals(1, duration.denominator)
        assertEquals(0.0, duration.value!!, 0.0)
        assertEquals(1, duration.exclusions["TASK_DURATION_INVALID"])
        assertEquals(2, duration.exclusions["NOT_SCORED_EXECUTION"])
    }

    @Test fun verifiedPairedTasksCanEstablishASuiteScopedWinner() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val comparison = benchmarkEngineeringComparison(fixture.runs())
        assertEquals(BenchmarkEngineeringComparisonState.SUPERIOR_ON_SUITE, comparison.state)
        assertEquals("a", comparison.winnerUid)
        assertEquals(listOf(36, 0), comparison.resolvedCounts)
        assertEquals(listOf(36, 36), comparison.eligibleCounts)
        assertEquals(36, comparison.matchedTasks)
        assertEquals(12, comparison.uniqueFamilies)
        assertTrue(comparison.lower95!! > 0.0)
        assertTrue(comparison.lower95 < 100.0)
        assertEquals(100.0, comparison.upper95!!, 0.0)
        assertTrue(comparison.reason.contains("this lane, suite"))
    }

    @Test fun identicalScoresAndMixedEvidenceRemainInconclusive() {
        val fixture = BenchmarkEngineeringTestFixtures()
        for (runs in listOf(fixture.runs { _, _, _ -> true }, fixture.runs { profile, task, _ -> task % 3 == 0 || task % 3 == profile + 1 })) {
            val comparison = benchmarkEngineeringComparison(runs)
            assertEquals(BenchmarkEngineeringComparisonState.INCONCLUSIVE, comparison.state)
            assertNull(comparison.winnerUid)
            assertEquals(0.0, comparison.deltaPercentagePoints!!, 0.0)
        }
    }

    @Test fun variantsAndRepeatsDoNotInflateIndependentFamilyCount() {
        val fixture = BenchmarkEngineeringTestFixtures(families = 2, variants = 20, repeats = 10)
        val comparison = benchmarkEngineeringComparison(fixture.runs())
        assertEquals(400, comparison.matchedTasks)
        assertEquals(2, comparison.uniqueFamilies)
        assertEquals(BenchmarkEngineeringComparisonState.INSUFFICIENT_EVIDENCE, comparison.state)
        assertNull(comparison.winnerUid)
        assertEquals(.5, exactPairedSignProbability(2, 0), 0.0)
    }

    @Test fun oneRepeatCannotProduceAnEstablishedWinner() {
        val comparison = benchmarkEngineeringComparison(BenchmarkEngineeringTestFixtures(repeats = 1).runs())
        assertEquals(BenchmarkEngineeringComparisonState.INSUFFICIENT_EVIDENCE, comparison.state)
        assertNull(comparison.winnerUid)
    }

    @Test fun unsupportedAndInfrastructureEvidenceBlockWinnerWithoutBecomingModelZeros() {
        val fixture = BenchmarkEngineeringTestFixtures()
        for (domain in listOf(BenchmarkEngineeringFailureDomain.UNSUPPORTED, BenchmarkEngineeringFailureDomain.INFRASTRUCTURE, BenchmarkEngineeringFailureDomain.HARNESS)) {
            val runs = fixture.runs().toMutableList()
            val original = runs[1].samples.first()
            val unavailable = original.copy(outcome = BenchmarkOutcome.ERROR, engineeringVerification = original.engineeringVerification!!.copy(failureDomain = domain))
            runs[1] = runs[1].copy(samples = listOf(unavailable) + runs[1].samples.drop(1))
            val comparison = benchmarkEngineeringComparison(runs)
            assertEquals(BenchmarkEngineeringComparisonState.INCOMPLETE, comparison.state)
            assertEquals(35, comparison.matchedTasks)
            assertEquals(listOf(36, 35), comparison.eligibleCounts)
            assertEquals(1, comparison.excludedPairs[domain.name])
            assertNull(comparison.winnerUid)
        }
    }

    @Test fun trustedModelRejectionCountsAsFailureEvenWhenInvalidPatchCannotRun() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val test = fixture.cases.first()
        val rejected = fixture.sample(test, false).copy(
            engineeringVerification = fixture.verification(test, false).copy(
                independentChecksExecuted = false,
                requiredChecksKnown = false,
                hiddenChecksPassed = null,
                regressionPassed = null,
                totalChecks = null,
                passedChecks = null,
                reasonCode = "INVALID_PATCH"
            )
        )
        assertEquals(false, benchmarkEngineeringTaskResult(fixture.plan, test, rejected))
        assertNull(benchmarkEngineeringTaskResult(fixture.plan, test, rejected.copy(engineeringVerification = null)))
    }

    @Test fun alteredOrDuplicateTrialIdentityCannotEstablishWinner() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val original = fixture.runs()
        val changed = original.first().copy(appCommit = "c".repeat(40))
        for (runs in listOf(listOf(changed) + original.drop(1), original + original.first(), listOf(original.first().copy(configKey = benchmarkHash("other settings"))) + original.drop(1))) {
            val result = benchmarkEngineeringComparison(runs)
            assertEquals(BenchmarkEngineeringComparisonState.INCOMPARABLE, result.state)
            assertNull(result.winnerUid)
        }
    }

    @Test fun foreignRunOrFixtureOwnershipCannotQualifyPairedOrAggregateResults() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val original = fixture.runs()
        val first = original.first()
        val malformed = listOf(
            first.copy(id = ""),
            first.copy(batchId = "foreign-experiment"),
            first.copy(mode = BenchmarkMode.FULL),
            first.copy(fixtureManifestHash = null),
            first.copy(fixtureManifestHash = benchmarkHash("different manifest")),
            first.copy(samples = first.samples + first.samples.first()),
            first.copy(samples = first.samples + first.samples.first().copy(testId = "foreign-case"))
        )
        for (run in malformed) {
            val runs = listOf(run) + original.drop(1)
            assertTrue(benchmarkEngineeringMetricResults(runs).isEmpty())
            val result = benchmarkEngineeringComparison(runs)
            assertEquals(BenchmarkEngineeringComparisonState.INCOMPARABLE, result.state)
            assertEquals(0, result.matchedTasks)
            assertEquals(listOf(0, 0), result.eligibleCounts)
            assertNull(result.deltaPercentagePoints)
            assertNull(result.winnerUid)
            assertFalse(result.settingsVerified)
        }
        assertEquals(BenchmarkEngineeringComparisonState.SUPERIOR_ON_SUITE, benchmarkEngineeringComparison(original).state)
        assertTrue(benchmarkEngineeringMetricResults(original).isNotEmpty())
        val incomplete = listOf(first.copy(samples = first.samples.dropLast(1))) + original.drop(1)
        assertEquals(BenchmarkEngineeringComparisonState.INCOMPLETE, benchmarkEngineeringComparison(incomplete).state)
        assertTrue(benchmarkEngineeringMetricResults(incomplete).isNotEmpty())
    }

    @Test fun bestAttemptNeverReplacesTheFinalDeliveredArtifact() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val runs = fixture.runs { _, _, _ -> false }.map { run ->
            run.copy(samples = run.samples.map { it.copy(engineeringVerification = it.engineeringVerification!!.copy(bestAttemptPassed = true, firstAttemptPassed = true)) })
        }
        val comparison = benchmarkEngineeringComparison(runs)
        assertEquals(listOf(0, 0), comparison.resolvedCounts)
        assertEquals(listOf(36, 36), comparison.bestAttemptCounts)
        assertEquals(listOf(36, 36), comparison.firstAttemptCounts)
        assertEquals(listOf(0, 0), comparison.finalArtifactCounts)
        assertNull(comparison.winnerUid)
    }

    @Test fun passingProseAndWrongFixtureReceiptDoNotQualify() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val test = fixture.cases.first()
        val sample = fixture.sample(test, true)
        assertNull(benchmarkEngineeringTaskResult(fixture.plan, test, sample.copy(engineeringVerification = null, finalAnswer = "All tests pass")))
        assertNull(benchmarkEngineeringTaskResult(fixture.plan, test, sample.copy(engineeringVerification = sample.engineeringVerification!!.copy(fixtureDigest = benchmarkHash("different fixture")))))
        assertFalse(sample.engineeringVerification!!.copy(totalChecks = 0, passedChecks = 0).taskComplete(fixture.plan, test))
    }

    @Test fun liveReadbackMustMatchTheExactTestedRevision() {
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB)
        val test = fixture.cases.first()
        val receipt = fixture.verification(test, true)
        assertTrue(receipt.taskComplete(fixture.plan, test))
        assertFalse(receipt.copy(publishedRevision = "c".repeat(40)).taskComplete(fixture.plan, test))
        assertFalse(receipt.copy(remoteReadbackVerified = null).taskComplete(fixture.plan, test))
    }

    @Test fun localGenerationContractCanEstablishOnlyAnExplicitFailureWithoutGraderClaims() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val test = fixture.cases.first()
        val local = fixture.verification(test, false).copy(
            verificationScope = "LOCAL_GENERATION_CONTRACT",
            independentChecksExecuted = false, requiredChecksKnown = false,
            hiddenChecksPassed = null, regressionPassed = null, integrityPassed = null,
            testedRevision = null, publishedRevision = null, remoteReadbackVerified = null,
            passedChecks = null, totalChecks = null
        )
        assertTrue(local.boundTo(fixture.plan, test))
        assertFalse(local.taskComplete(fixture.plan, test))
        assertEquals(false, benchmarkEngineeringTaskResult(fixture.plan, test, fixture.sample(test, false).copy(engineeringVerification = local)))
        assertFalse(local.copy(finalArtifactPassed = true).boundTo(fixture.plan, test))
        assertFalse(local.copy(independentChecksExecuted = true).boundTo(fixture.plan, test))
        assertFalse(local.copy(remoteReadbackVerified = true).boundTo(fixture.plan, test))
        assertFalse(local.copy(verificationScope = "MODEL_SAID_SO").boundTo(fixture.plan, test))
    }

    @Test fun strictSettingsMustBeConfirmedButSavedProfileComparisonStaysExplicit() {
        val fixture = BenchmarkEngineeringTestFixtures(policy = BenchmarkExecutionPolicy.DETERMINISTIC_CAPABILITY_V1)
        val runs = fixture.runs().map { it.copy(samples = it.samples.map { sample -> sample.copy(effectiveSettingsConfirmed = false) }) }
        val result = benchmarkEngineeringComparison(runs)
        assertEquals(BenchmarkEngineeringComparisonState.INSUFFICIENT_EVIDENCE, result.state)
        assertFalse(result.settingsVerified)
        assertNull(result.winnerUid)
    }

    @Test fun largeSignTestsDoNotUnderflowToFalseSignificance() {
        assertEquals(1.0, exactPairedSignProbability(1_000, 1_000), 0.0)
        val nearTie = exactPairedSignProbability(1_001, 999)
        assertTrue(nearTie in 0.97..0.99)
        assertEquals(nearTie, exactPairedSignProbability(999, 1_001), 0.0)
        val clearDifference = exactPairedSignProbability(1_100, 900)
        assertTrue(clearDifference in 0.000001..0.0001)
        assertEquals(0.5, exactPairedSignProbability(2, 0), 1e-12)
        assertEquals(1.0, exactPairedSignProbability(0, 0), 0.0)
        assertEquals("benchmark-engineering-comparison-v4", benchmarkEngineeringComparison(BenchmarkEngineeringTestFixtures().runs()).comparisonPolicy)
    }

    @Test fun unanimousWinsRetainFiniteSampleUncertainty() {
        val unanimous = pairedFamilyInterval(List(12) { 1.0 })!!
        assertTrue(unanimous.first in 0.21..0.22)
        assertEquals(1.0, unanimous.second, 0.0)
        val values = listOf(-1.0, 1.0, 0.0, .5, 1.0, 1.0)
        assertEquals(pairedFamilyInterval(values), pairedFamilyInterval(values))
        assertNull(pairedFamilyInterval(listOf(1.0)))
        assertNull(pairedFamilyInterval(listOf(Double.NaN, 1.0)))
    }

    @Test fun observedSetupTotalsCanAccumulateWithoutChangingTheFrozenExperiment() {
        val fixture = BenchmarkEngineeringTestFixtures()
        val runs = fixture.runs().mapIndexed { index, run -> run.copy(engineeringPlan = fixture.plan.copy(externalSetupMs = 20L * index, externalSetupRequestCount = 2 * index)) }
        val result = benchmarkEngineeringComparison(runs)
        assertEquals(BenchmarkEngineeringComparisonState.SUPERIOR_ON_SUITE, result.state)
        assertEquals(fixture.plan.cohortId, result.cohortId)
    }
}
