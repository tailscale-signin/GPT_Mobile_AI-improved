package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkAssistedEfficiencyTest {
    private fun repair() = BenchmarkFinalRepairReceipt(
        kind = "LENGTH", outcome = "PASSED", sourceAnswerHash = "original", answer = "repaired", answerHash = "repaired",
        durationMs = 500, inputTokens = 24, outputTokens = 7, reasoningTokens = 2, terminalReceived = true,
        finishReason = "stop", validation = null, requestDispatched = true,
        inputTokenConfidence = "final_reported", outputTokenConfidence = "final_reported"
    )

    @Test fun repeatedLegacyFixturesAndConflictingAttemptReceiptsDoNotSilentlyLoseUsage() {
        val sample = BenchmarkSample(
            "repeat", "Repeat", "task", BenchmarkOutcome.PASSED, 100,
            inputTokens = 10, outputTokens = 20, estimatedTokens = false,
            inputTokenConfidence = "final_reported", outputTokenConfidence = "final_reported",
            requestDispatched = true
        )
        fun efficiency(samples: List<BenchmarkSample>) = benchmarkTaskEfficiency(
            BenchmarkRun("run", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 1, samples)
        )
        val repeated = efficiency(listOf(sample, sample.copy(durationMs = 200)))
        assertEquals(20L, repeated.allInInputTokens)
        assertEquals(40L, repeated.allInOutputTokens)

        val identified = sample.copy(attemptId = "attempt", physicalRequestIds = listOf("physical"))
        assertEquals(10L, efficiency(listOf(identified, identified)).allInInputTokens)
        val conflict = efficiency(listOf(identified, identified.copy(inputTokens = 11)))
        assertNull(conflict.allInInputTokens)
        assertNull(conflict.allInOutputTokens)
        assertNull(conflict.allInApiCostEstimateMicros)
        assertEquals(1, conflict.allInCostExclusions["conflicting_effort_identity"])
        assertNull(benchmarkMeasuredTokenTotal(listOf(identified, identified.copy(attemptId = "other")), input = true))
    }

    @Test fun legacyTimingRejectsNegativeOrOverflowingRepairDuration() {
        val sample = BenchmarkSample(
            "legacy",
            "Legacy",
            "task",
            BenchmarkOutcome.FAILED,
            1000,
            requestDispatched = true,
            assistedOutcome = BenchmarkAssistedOutcome(false, false, false, repair = repair())
        )
        fun efficiency(value: BenchmarkSample) = benchmarkTaskEfficiency(
            BenchmarkRun("run", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 1, listOf(value))
        )
        assertEquals(1500L, efficiency(sample).elapsedMs)
        val negative = sample.copy(assistedOutcome = sample.assistedOutcome?.copy(repair = repair().copy(durationMs = -1)))
        assertNull(efficiency(negative).elapsedMs)
        assertEquals(1, efficiency(negative).missingTimingTasks)
        assertNull(efficiency(sample.copy(durationMs = Long.MAX_VALUE)).elapsedMs)
        assertEquals(1, efficiency(sample.copy(durationMs = Long.MAX_VALUE)).missingTimingTasks)
        assertEquals(1600L, efficiency(sample.copy(endToEndDurationMs = 1600)).elapsedMs)
        assertNull(efficiency(sample.copy(endToEndDurationMs = -1)).elapsedMs)
        assertEquals(BenchmarkOutcome.FAILED, sample.outcome)
    }

    @Test fun invalidWallClockBoundsCannotQualifyAllInEfficiency() {
        val run = BenchmarkRun("run", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 1, endedAt = 1001)
        assertEquals(1000L, benchmarkTaskEfficiency(run).allInElapsedMs)
        assertNull(benchmarkTaskEfficiency(run.copy(startedAt = Long.MIN_VALUE, endedAt = Long.MAX_VALUE)).allInElapsedMs)
        assertNull(benchmarkTaskEfficiency(run.copy(startedAt = -10)).allInElapsedMs)
        assertNull(benchmarkTaskEfficiency(run.copy(endedAt = 0)).allInElapsedMs)
        assertNull(benchmarkTaskEfficiency(run.copy(finished = false)).allInElapsedMs)
        assertNull(benchmarkElapsedBetween(1, null))
        assertEquals(0L, benchmarkElapsedBetween(1, 1))
        assertEquals(Long.MAX_VALUE, benchmarkElapsedBetween(0, Long.MAX_VALUE))
    }

    @Test fun assistedRepairUsageIsCountedOnceWhileStrictGradeAndRawTimingStayOriginal() {
        val original = BenchmarkSample(
            "speed", "Speed", "speed", BenchmarkOutcome.FAILED, 1000, firstTextMs = 100, lastTextMs = 900,
            inputTokens = 100, outputTokens = 10, outputCharacters = 30, chunks = 2, referenceDecodeTokens = 20,
            inputTokenConfidence = "final_reported", outputTokenConfidence = "final_reported", estimatedTokens = false,
            attemptId = "attempt", physicalRequestIds = listOf("original", "repair"), requestDispatched = true,
            terminalReceived = true, endToEndDurationMs = 1600,
            assistedOutcome = BenchmarkAssistedOutcome(false, false, false, repair = repair(), taskValidationPassed = true)
        )
        val run = BenchmarkRun("run", "p", "p", "OPENAI", "m", "k", false, BenchmarkMode.STANDARD, 1, listOf(original), endedAt = 1601, plannedTrials = 1)
        val efficiency = benchmarkTaskEfficiency(run)
        assertEquals(124L, efficiency.allInInputTokens)
        assertEquals(17L, efficiency.allInOutputTokens)
        assertEquals(2, efficiency.allInPhysicalRequests)
        assertEquals(1600L, efficiency.elapsedMs)
        assertEquals(500L, efficiency.assistedRepairElapsedMs)
        assertEquals(0, efficiency.successfulTasks)
        assertEquals(1, benchmarkOutcomeSummary(run).assistedDelivered)
        for (invalid in listOf(
            repair().copy(terminalReceived = false),
            repair().copy(requestDispatched = false),
            repair().copy(outcome = "FAILED"),
            repair().copy(validation = BenchmarkValidationResult("benchmark-validator-v8", false))
        )) {
            val sample = original.copy(assistedOutcome = original.assistedOutcome?.copy(repair = invalid))
            assertEquals(0, benchmarkOutcomeSummary(run.copy(samples = listOf(sample))).assistedDelivered)
        }
        assertEquals(100, original.inputTokens)
        assertEquals(BenchmarkOutcome.FAILED, original.outcome)
        assertNull(efficiency.allInApiCostEstimateMicros)
        val partial = original.copy(assistedOutcome = original.assistedOutcome?.copy(repair = repair().copy(inputTokenConfidence = "partial_observation")))
        assertNull(benchmarkMeasuredTokenTotal(listOf(partial), input = true))
        assertEquals(17L, benchmarkMeasuredTokenTotal(listOf(partial), input = false))
    }

    @Test fun retainedAssistedRepairCutoffCannotQualifyZeroBudgetFailures() {
        val sample = BenchmarkSample(
            "repair",
            "Repair",
            "text",
            BenchmarkOutcome.PASSED,
            requestDispatched = true,
            terminalReceived = true,
            finishReason = "stop"
        )
        for (reason in listOf("length", " MAX_TOKENS ", "output_limit", "stop", null)) {
            val repaired = sample.copy(
                assistedOutcome = BenchmarkAssistedOutcome(
                    false,
                    false,
                    false,
                    repair = repair().copy(outcome = "FAILED", finishReason = reason)
                )
            )
            val expected = if (reason == null || reason == "stop") 0 else 1
            assertEquals(BenchmarkAcceptanceBudgetEvidence(expected, expected), benchmarkAcceptanceBudgetEvidence(listOf(repaired)))
            assertEquals(BenchmarkOutcome.PASSED, repaired.outcome)
            if (expected == 1) {
                val dual = repaired.copy(finishReason = "length")
                assertEquals(BenchmarkAcceptanceBudgetEvidence(1, 1), benchmarkAcceptanceBudgetEvidence(listOf(dual)))
            }
        }
    }

    @Test fun malformedCutoffMarkersCannotQualifyZeroBudgetFailures() {
        val sample = BenchmarkSample(
            "cutoff-marker",
            "Cutoff marker",
            "text",
            BenchmarkOutcome.PASSED,
            requestDispatched = true,
            terminalReceived = true,
            finishReason = "stop"
        )
        for (marker in listOf("", " ", "\t")) {
            val invalid = listOf(
                sample.copy(finishReason = marker),
                sample.copy(failureCategory = marker),
                sample.copy(
                    assistedOutcome = BenchmarkAssistedOutcome(
                        false,
                        false,
                        false,
                        repair = repair().copy(finishReason = marker)
                    )
                )
            )
            for (candidate in invalid) {
                assertNull(benchmarkAcceptanceOutputCutoff(candidate))
                assertEquals(BenchmarkAcceptanceBudgetEvidence(0, null), benchmarkAcceptanceBudgetEvidence(listOf(candidate)))
                assertEquals(true, benchmarkAcceptanceOutputCutoff(candidate.copy(finishReason = "length")))
            }
        }
        assertNull(benchmarkAcceptanceOutputCutoff(sample.copy(failureCategory = " OTHER ")))
        assertEquals(false, benchmarkAcceptanceOutputCutoff(sample.copy(finishReason = null)))
        assertEquals(false, benchmarkAcceptanceOutputCutoff(sample.copy(failureCategory = "OTHER")))
    }
}
