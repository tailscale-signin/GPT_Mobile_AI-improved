package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkAssistedOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkFixtureCallReceipt
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRoundMetrics
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkToolAssessment
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkValidationResult
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkAcceptanceEngineeringDelivery
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkAcceptanceFirstPass
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkIndependentOutcomeEvidence
import dev.chungjungsoo.gptmobile.data.benchmark.benchmarkOutcomeSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkOutcomePresentationTest {
    private fun run() = BenchmarkRun(
        "run", "p", "p", "OPENROUTER", "alias", "key", false, BenchmarkMode.STANDARD, 1,
        samples = listOf(BenchmarkSample("speed", "Speed", "speed", BenchmarkOutcome.ERROR, 100, outputTokens = 768, reasoningTokens = 768, outputCharacters = 0, finishReason = "length", failureCategory = "NO_VISIBLE_ANSWER", terminalReceived = true, requestDispatched = true)),
        plannedTrials = 1, suiteVersion = 15, measurementVersion = 4, stoppedReason = "Output limit"
    )

    @Test fun starvedRunShowsPlannedCountsUnknownsAndAnActionWithoutInventingContinuation() {
        val lines = benchmarkOutcomeLines(run()).joinToString("\n")
        assertTrue(lines.contains("Strict planned task success: 0/1"))
        assertTrue(lines.contains("percentage unavailable"))
        assertTrue(lines.contains("All-in cost: unknown"))
        assertTrue(lines.contains("1 unconfirmed"))
        assertTrue(lines.contains("Observed model: unknown"))
        assertTrue(lines.contains("visible-answer budget policy"))
        assertFalse(lines.contains("will resume"))
    }

    @Test fun recoveredStrictFailureRetainsIndependentCompletionAndNonProgressEvidence() {
        val sample = BenchmarkSample(
            "engineering", "Engineering", "tools", BenchmarkOutcome.FAILED, 100,
            outputCharacters = 12, requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(false, true, true, true, true, true, null, false, 3, 3, 0, workflowCompleted = true),
            assistedOutcome = BenchmarkAssistedOutcome(true, true, false),
            fixtureCallReceipts = listOf(
                BenchmarkFixtureCallReceipt(1, 0, "archive", "archive", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = false),
                BenchmarkFixtureCallReceipt(2, 1, "overview", "overview", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = false),
                BenchmarkFixtureCallReceipt(3, 1, "correct", "current", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = true)
            )
        )
        val evidence = benchmarkIndependentOutcomeEvidence(listOf(sample))
        assertEquals(1, evidence.factualValueMatched)
        assertEquals(1, evidence.verifiedWorkflowAnswerDelivered)
        assertEquals(0, evidence.correctedFormatDeliveries)
        assertEquals(2, evidence.nonProgressSuccessfulCalls)
        assertEquals(1, evidence.exclusivelyNonProgressRounds)
        assertEquals(0, evidence.publicProgressObserved)
        val lines = benchmarkOutcomeLines(run().copy(samples = listOf(sample))).joinToString("\n")
        assertTrue(lines.contains("Strict planned task success: 0/1"))
        assertTrue(lines.contains("Verified workflow and matching original answer: 1/1"))
        assertFalse(lines.contains("Assisted delivery:"))
        val ambiguous = benchmarkIndependentOutcomeEvidence(listOf(sample, sample))
        assertEquals(0, ambiguous.terminalCases)
        assertEquals(1, ambiguous.duplicateCaseIdentities)
    }

    @Test fun acceptanceWorkflowEvidenceRejectsContradictoryRecoveryWithoutRegrading() {
        val assessment = BenchmarkToolAssessment(
            true, true, true, true, true, true, null, false, 2, 2, 0,
            workflowCompleted = true,
            firstPassWorkflowCompleted = true,
            recoveredWorkflowCompleted = false
        )
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            evidenceScope = "OFFLINE_ENGINEERING_SIMULATION",
            requestDispatched = true,
            terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = assessment
        )
        assertEquals(true, benchmarkAcceptanceFirstPass(sample))
        assertEquals(true, benchmarkAcceptanceEngineeringDelivery(sample))
        val recovered = sample.copy(toolAssessment = assessment.copy(firstPassWorkflowCompleted = false, recoveredWorkflowCompleted = true))
        assertEquals(false, benchmarkAcceptanceFirstPass(recovered))
        assertEquals(true, benchmarkAcceptanceEngineeringDelivery(recovered))
        val incomplete = sample.copy(toolAssessment = assessment.copy(workflowCompleted = false, firstPassWorkflowCompleted = false))
        assertEquals(false, benchmarkAcceptanceFirstPass(incomplete))
        assertEquals(false, benchmarkAcceptanceEngineeringDelivery(incomplete))
        val contradictory = listOf(
            sample.copy(toolAssessment = assessment.copy(recoveredWorkflowCompleted = true)),
            recovered.copy(toolAssessment = recovered.toolAssessment?.copy(workflowCompleted = false)),
            sample.copy(toolAssessment = assessment.copy(workflowCompleted = false)),
            sample.copy(toolAssessment = assessment.copy(attemptedCalls = 0, successfulCalls = 0)),
            sample.copy(toolAssessment = assessment.copy(successfulCalls = 3)),
            sample.copy(toolAssessment = assessment.copy(attemptedCalls = -1)),
            sample.copy(terminalReceived = false),
            sample.copy(requestDispatched = false),
            sample.copy(requestAdmitted = false)
        )
        for (invalid in contradictory) {
            assertNull(benchmarkAcceptanceFirstPass(invalid))
            assertNull(benchmarkAcceptanceEngineeringDelivery(invalid))
            assertEquals(BenchmarkOutcome.FAILED, invalid.outcome)
        }
        assertNull(benchmarkAcceptanceEngineeringDelivery(sample.copy(evidenceScope = "LEGACY_UNCLASSIFIED")))
        assertEquals(false, benchmarkAcceptanceEngineeringDelivery(sample.copy(validation = sample.validation?.copy(formatCompliant = false))))
        assertNull(benchmarkAcceptanceEngineeringDelivery(sample.copy(validation = null)))
        for (status in listOf(null, 200, 201, 299)) {
            val valid = sample.copy(providerHttpStatus = status)
            assertEquals(true, benchmarkAcceptanceFirstPass(valid))
            assertEquals(true, benchmarkAcceptanceEngineeringDelivery(valid))
        }
        for (status in listOf(Int.MIN_VALUE, 0, 199, 300, 401, 429, 503, 600, Int.MAX_VALUE)) {
            val invalid = sample.copy(providerHttpStatus = status)
            assertNull(benchmarkAcceptanceFirstPass(invalid))
            assertNull(benchmarkAcceptanceEngineeringDelivery(invalid))
            assertEquals(false, benchmarkAcceptanceFirstPass(recovered.copy(providerHttpStatus = status)))
            assertNull(benchmarkAcceptanceEngineeringDelivery(recovered.copy(providerHttpStatus = status)))
            assertEquals(false, benchmarkAcceptanceFirstPass(incomplete.copy(providerHttpStatus = status)))
            assertEquals(false, benchmarkAcceptanceEngineeringDelivery(incomplete.copy(providerHttpStatus = status)))
            assertEquals(BenchmarkOutcome.FAILED, invalid.outcome)
        }
    }

    @Test fun originalWorkflowDeliveryRequiresSettledGenerationWithoutRegrading() {
        val assessment = BenchmarkToolAssessment(
            true, true, true, true, true, true, null, false, 2, 2, 0,
            workflowCompleted = true,
            firstPassWorkflowCompleted = true
        )
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            evidenceScope = "OFFLINE_ENGINEERING_SIMULATION",
            requestDispatched = true,
            terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = assessment,
            endToEndDurationMs = 100
        )
        val cutoff = BenchmarkRoundMetrics(0, 10, 768, false, "length", true)
        val stop = BenchmarkRoundMetrics(1, 20, 10, false, "stop", true)
        val invalidSamples = listOf(
            sample.copy(finishReason = "length"),
            sample.copy(finishReason = "blocked"),
            sample.copy(finishReason = "REFUSAL"),
            sample.copy(finishReason = " content_filter "),
            sample.copy(finishReason = "error"),
            sample.copy(finishReason = "incomplete"),
            sample.copy(finishReason = "canceled"),
            sample.copy(finishReason = "tool_calls"),
            sample.copy(finishReason = " "),
            sample.copy(answerTruncated = true),
            sample.copy(rounds = listOf(cutoff, stop), finishReason = "stop"),
            sample.copy(rounds = listOf(stop.copy(finishReason = " "))),
            sample.copy(failureCategory = "OUTPUT_BUDGET_EXHAUSTED"),
            sample.copy(failureCategory = " ")
        )
        assertEquals(true, benchmarkAcceptanceEngineeringDelivery(sample))
        assertEquals(true, benchmarkAcceptanceEngineeringDelivery(sample.copy(rounds = listOf(stop))))
        val toolRound = cutoff.copy(finishReason = "tool_calls")
        assertEquals(true, benchmarkAcceptanceEngineeringDelivery(sample.copy(rounds = listOf(toolRound, stop), finishReason = "stop")))
        for (invalid in invalidSamples) {
            assertNull(benchmarkAcceptanceEngineeringDelivery(invalid))
            val evidence = benchmarkIndependentOutcomeEvidence(listOf(invalid))
            assertEquals(1, evidence.factualValueMatched)
            assertEquals(0, evidence.verifiedWorkflowAnswerDelivered)
            assertEquals(0, evidence.verifiedWorkflowAnswerObserved)
            assertEquals(0, evidence.workloadEvidence?.single()?.verifiedEfficiency?.verifiedCases)
            assertEquals(BenchmarkOutcome.FAILED, invalid.outcome)
            val incomplete = invalid.copy(toolAssessment = assessment.copy(workflowCompleted = false, firstPassWorkflowCompleted = false))
            assertEquals(false, benchmarkAcceptanceEngineeringDelivery(incomplete))
        }
        // A rejected request never ran, so it is not a terminal case and has no value to match.
        val rejected = sample.copy(providerHttpStatus = 429)
        assertNull(benchmarkAcceptanceEngineeringDelivery(rejected))
        assertEquals(0, benchmarkIndependentOutcomeEvidence(listOf(rejected)).terminalCases)
        // Tool completion and original answer delivery are deliberately distinct.
        assertEquals(true, benchmarkAcceptanceFirstPass(sample.copy(finishReason = "length")))
    }

    @Test fun originalWorkflowMatchIsNotAnAssistedDelivery() {
        val original = BenchmarkSample(
            "original",
            "Original",
            "tools",
            BenchmarkOutcome.PASSED,
            100,
            requestDispatched = true,
            terminalReceived = true,
            assistedOutcome = BenchmarkAssistedOutcome(true, true, false, taskValidationPassed = true)
        )
        val corrected = original.copy(
            testId = "corrected",
            outcome = BenchmarkOutcome.FAILED,
            assistedOutcome = BenchmarkAssistedOutcome(true, true, true)
        )
        val unverified = corrected.copy(
            testId = "unverified",
            assistedOutcome = BenchmarkAssistedOutcome(false, true, true)
        )
        val incomplete = corrected.copy(testId = "incomplete", terminalReceived = false)
        val duplicate = corrected.copy(testId = "duplicate")
        val summary = benchmarkOutcomeSummary(
            run().copy(samples = listOf(original, corrected, unverified, incomplete, duplicate, duplicate))
        )
        assertEquals(1, summary.assistedDelivered)
        assertEquals(1, summary.strictPassed)
        assertEquals("benchmark-outcome-axes-v3", summary.policy)
    }

    @Test fun workloadAxesKeepFixtureAndLiveEvidenceSeparateAndExcludeAmbiguousCases() {
        val simulated = BenchmarkSample(
            "simulated", "Simulated", "tools", BenchmarkOutcome.FAILED, 100,
            workload = "repository", evidenceScope = "OFFLINE_ENGINEERING_SIMULATION",
            requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 2, 2, 0, workflowCompleted = true)
        )
        val other = simulated.copy(testId = "other", evidenceScope = "LEGACY_UNCLASSIFIED", validation = null, toolAssessment = null)
        val duplicate = simulated.copy(testId = "duplicate")
        val samples = listOf(simulated, other, duplicate, duplicate)
        val evidence = requireNotNull(benchmarkIndependentOutcomeEvidence(samples).workloadEvidence)
        assertEquals(2, evidence.size)
        val fixture = evidence.single { it.evidenceScope == "OFFLINE_ENGINEERING_SIMULATION" }
        assertEquals(1, fixture.terminalCases)
        assertEquals(0, fixture.strictPassed)
        assertEquals(1, fixture.workflowAnswerDelivered)
        val unknown = evidence.single { it.evidenceScope == "LEGACY_UNCLASSIFIED" }
        assertEquals(0, unknown.workflowAnswerObserved)
        val lines = benchmarkCapabilityLines(run().copy(samples = samples)).joinToString("\n")
        assertTrue(lines.contains("tools / repository [OFFLINE_ENGINEERING_SIMULATION]: strict 0/1"))
        assertTrue(lines.contains("verified workflow 1/1 observed"))
        assertTrue(lines.contains("tools / repository [LEGACY_UNCLASSIFIED]: strict 0/1"))
    }

    @Test fun verifiedEfficiencyExcludesFailedDeliveryAndAmbiguousCallEvidence() {
        val receipt = BenchmarkFixtureCallReceipt(1, 1, "call", "tool", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = true)
        val delivered = BenchmarkSample(
            "verified", "Verified", "tools", BenchmarkOutcome.FAILED, 100,
            endToEndDurationMs = 100, requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 1, 1, 0, workflowCompleted = true),
            fixtureCallReceipts = listOf(receipt, receipt)
        )
        val slow = delivered.copy(testId = "slow", endToEndDurationMs = 300, fixtureCallReceipts = listOf(receipt, receipt.copy(relevantProgress = false)))
        val unknownTime = delivered.copy(testId = "unknown", endToEndDurationMs = null, fixtureCallReceipts = emptyList())
        val failed = delivered.copy(testId = "failed", endToEndDurationMs = 1, validation = delivered.validation?.copy(factualCorrect = false))
        val evidence = requireNotNull(benchmarkIndependentOutcomeEvidence(listOf(delivered, slow, unknownTime, failed)).workloadEvidence).single()
        val efficiency = requireNotNull(evidence.verifiedEfficiency)
        assertEquals(0, evidence.strictPassed)
        assertEquals(3, efficiency.verifiedCases)
        assertEquals(2, efficiency.timedCases)
        assertEquals(200.0, requireNotNull(efficiency.medianEndToEndMs), 0.0)
        assertNull(efficiency.p95EndToEndMs)
        assertNull(efficiency.medianRecordedRounds)
        assertEquals(1, efficiency.casesWithCompleteCallEvidence)
        assertEquals(1L, efficiency.relevantSuccessfulCalls)
        assertEquals(1L, efficiency.observedSuccessfulCalls)
    }

    @Test fun malformedProgressAndRoundReceiptsCannotQualifyEfficiency() {
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 0, 0, 0, workflowCompleted = true)
        )
        val round = BenchmarkRoundMetrics(1, 20, 10, false, "stop", true)
        val valid = sample.copy(firstPublicProgressMs = 0L, rounds = listOf(round))
        val invalid = sample.copy(
            testId = "invalid",
            firstPublicProgressMs = -1L,
            rounds = listOf(round.copy(round = -1))
        )
        val unknown = sample.copy(testId = "unknown", rounds = listOf(round.copy(terminalReceived = false)))
        val evidence = benchmarkIndependentOutcomeEvidence(listOf(valid, invalid, unknown))
        assertEquals(1, evidence.publicProgressObserved)
        assertEquals(3, evidence.verifiedWorkflowAnswerDelivered)
        assertEquals("benchmark-independent-outcome-evidence-v7", evidence.policy)
        val efficiency = requireNotNull(requireNotNull(evidence.workloadEvidence).single().verifiedEfficiency)
        assertEquals(1, efficiency.casesWithTerminalRounds)
        assertEquals(1.0, requireNotNull(efficiency.medianRecordedRounds), 0.0)
        assertEquals("benchmark-verified-workflow-efficiency-v5", efficiency.policy)
    }

    @Test fun conflictingCallReceiptsCannotEstablishNonProgress() {
        val receipt = BenchmarkFixtureCallReceipt(1, 1, "identity", "tool", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = false)
        val sample = BenchmarkSample(
            "case",
            "Case",
            "tools",
            BenchmarkOutcome.FAILED,
            100,
            requestDispatched = true,
            terminalReceived = true,
            fixtureCallReceipts = listOf(receipt, receipt, receipt.copy(round = 2, relevantProgress = true))
        )
        val conflicted = benchmarkIndependentOutcomeEvidence(listOf(sample))
        assertEquals(0, conflicted.nonProgressSuccessfulCalls)
        assertEquals(0, conflicted.exclusivelyNonProgressRounds)
        val identical = benchmarkIndependentOutcomeEvidence(listOf(sample.copy(fixtureCallReceipts = listOf(receipt, receipt))))
        assertEquals(1, identical.nonProgressSuccessfulCalls)
        assertEquals(0, identical.exclusivelyNonProgressRounds)
        val complete = benchmarkIndependentOutcomeEvidence(
            listOf(
                sample.copy(
                    toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 1, 1, 0),
                    fixtureCallReceipts = listOf(receipt, receipt)
                )
            )
        )
        assertEquals(1, complete.exclusivelyNonProgressRounds)
    }

    @Test fun incompleteInventoryAndConflictingOrdinalsCannotEstablishWholeRoundEvidence() {
        val receipt = BenchmarkFixtureCallReceipt(1, 0, "first", "tool", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = false)
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 2, 2, 0, workflowCompleted = true)
        )
        val incomplete = benchmarkIndependentOutcomeEvidence(listOf(sample.copy(fixtureCallReceipts = listOf(receipt))))
        assertEquals(1, incomplete.nonProgressSuccessfulCalls)
        assertEquals(0, incomplete.exclusivelyNonProgressRounds)
        for (invalid in listOf(
            receipt.copy(callIdHash = "second"),
            receipt.copy(ordinal = 2, callIdHash = ""),
            receipt.copy(ordinal = 3, callIdHash = "second"),
            receipt.copy(ordinal = 2, round = -1, callIdHash = "second")
        )) {
            val evidence = benchmarkIndependentOutcomeEvidence(listOf(sample.copy(fixtureCallReceipts = listOf(receipt, invalid))))
            assertEquals(0, evidence.exclusivelyNonProgressRounds)
            assertEquals(0, requireNotNull(requireNotNull(evidence.workloadEvidence).single().verifiedEfficiency).casesWithCompleteCallEvidence)
        }
        val complete = benchmarkIndependentOutcomeEvidence(
            listOf(sample.copy(fixtureCallReceipts = listOf(receipt, receipt.copy(ordinal = 2, callIdHash = "second"))))
        )
        assertEquals(2, complete.nonProgressSuccessfulCalls)
        assertEquals(1, complete.exclusivelyNonProgressRounds)
    }

    @Test fun unsettledCallsCannotEstablishCompleteInventoryOrWholeNonProgressRounds() {
        val first = BenchmarkFixtureCallReceipt(1, 0, "first", "tool", true, disposition = "EXECUTED_SUCCESS", dispatched = true, relevantProgress = false)
        val second = first.copy(ordinal = 2, round = 1, callIdHash = "second")
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 2, 1, 0, workflowCompleted = true)
        )
        fun checkInventory(other: BenchmarkFixtureCallReceipt, complete: Boolean) {
            val evidence = benchmarkIndependentOutcomeEvidence(listOf(sample.copy(fixtureCallReceipts = listOf(first, other))))
            assertEquals(1, evidence.nonProgressSuccessfulCalls)
            assertEquals(if (complete) 1 else 0, evidence.exclusivelyNonProgressRounds)
            val efficiency = requireNotNull(requireNotNull(evidence.workloadEvidence).single().verifiedEfficiency)
            assertEquals(if (complete) 1 else 0, efficiency.casesWithCompleteCallEvidence)
        }
        for (disposition in listOf("EXECUTED_EXPECTED_ERROR", "EXECUTED_ERROR", "REJECTED_BUDGET", "REJECTED_BEFORE_DISPATCH")) {
            val dispatched = disposition.startsWith("EXECUTED_")
            val settled = second.copy(disposition = disposition, dispatched = dispatched, relevantProgress = null)
            checkInventory(settled, true)
            checkInventory(settled.copy(dispatched = !dispatched), false)
            checkInventory(settled.copy(dispatched = null), false)
        }
        for (disposition in listOf("REQUESTED", "RESULT_OBSERVED_DISPATCH_UNCONFIRMED", "UNKNOWN", "")) {
            for (dispatched in listOf(true, false, null)) {
                checkInventory(second.copy(disposition = disposition, dispatched = dispatched), false)
            }
        }
    }

    @Test fun callRoundChronologyMustFollowGlobalOrdinal() {
        val first = BenchmarkFixtureCallReceipt(
            1,
            0,
            "first",
            "tool",
            true,
            disposition = "EXECUTED_SUCCESS",
            dispatched = true,
            relevantProgress = false
        )
        val second = first.copy(ordinal = 2, round = 2, callIdHash = "second")
        val sample = BenchmarkSample(
            "case", "Case", "tools", BenchmarkOutcome.FAILED, 100,
            requestDispatched = true, terminalReceived = true,
            validation = BenchmarkValidationResult("benchmark-validator-v8", false, factualCorrect = true, formatCompliant = true, protocolCompliant = true),
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 2, 2, 0, workflowCompleted = true)
        )
        fun check(calls: List<BenchmarkFixtureCallReceipt>, expectedRounds: Int) {
            val evidence = benchmarkIndependentOutcomeEvidence(listOf(sample.copy(fixtureCallReceipts = calls)))
            assertEquals(2, evidence.nonProgressSuccessfulCalls)
            assertEquals(expectedRounds, evidence.exclusivelyNonProgressRounds)
            val efficiency = requireNotNull(requireNotNull(evidence.workloadEvidence).single().verifiedEfficiency)
            assertEquals(if (expectedRounds > 0) 1 else 0, efficiency.casesWithCompleteCallEvidence)
        }
        check(listOf(first, second), 2)
        check(listOf(second, first), 2)
        check(listOf(first, first, second), 2)
        check(listOf(first, second.copy(round = 0)), 1)
        check(listOf(first, second.copy(round = Int.MAX_VALUE)), 2)
        check(listOf(first.copy(round = 3), second), 0)
        check(listOf(second, first.copy(round = 3)), 0)
    }

    @Test fun capabilityPopulationExcludesAmbiguousAndUnexecutedReceipts() {
        val valid = BenchmarkSample(
            "valid", "Valid", "tools", BenchmarkOutcome.FAILED, 100,
            evidenceScope = "OFFLINE_ENGINEERING_SIMULATION",
            requestDispatched = true, terminalReceived = true,
            toolAssessment = BenchmarkToolAssessment(true, true, true, true, true, true, null, false, 1, 1, 0, workflowCompleted = true)
        )
        val duplicate = valid.copy(testId = "duplicate")
        val shared = valid.copy(testId = "shared", attemptId = "shared-attempt")
        val pending = valid.copy(testId = "pending", terminalReceived = false)
        val measured = run().copy(
            samples = listOf(valid, duplicate, duplicate, shared, shared.copy(testId = "other"), pending)
        )
        val lines = benchmarkCapabilityLines(measured).joinToString("\n")
        assertTrue(lines.contains("Tool selection (qualified terminal cases): 1/1 observed"))
        assertTrue(lines.contains("Engineering workflow (recorded evidence scope): 1/1 observed"))
        assertTrue(lines.contains("Independent capability population: 1/6 recorded scored receipts; 5 excluded"))
        assertTrue(lines.contains("simulated workflows are not live engineering proof"))
        assertTrue(benchmarkOutcomeLines(measured).any { it.contains("2 cases with overlapping execution identities") })
    }

    @Test fun presentationCacheReusesStableEvidenceButInvalidatesChangedAttemptAndBoundsHistory() {
        val cache = BenchmarkPresentationCache(capacity = 2)
        val original = run()
        cache.metrics(original)
        cache.score(original)
        assertEquals(1L, cache.computations)
        val changed = original.copy(stoppedReason = null, samples = original.samples.map { it.copy(outcome = BenchmarkOutcome.PASSED) })
        assertEquals(1, cache.metrics(changed).first { it.id == "planned_task_success" }.numerator)
        assertEquals(2L, cache.computations)
        cache.metrics(original.copy(id = "second"))
        cache.metrics(original.copy(id = "third"))
        assertEquals(2, cache.retainedRuns)
        cache.metrics(changed)
        assertEquals(5L, cache.computations)
    }
}
