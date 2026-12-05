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
        assertEquals(100, original.inputTokens)
        assertEquals(BenchmarkOutcome.FAILED, original.outcome)
        assertNull(efficiency.allInApiCostEstimateMicros)
        val partial = original.copy(assistedOutcome = original.assistedOutcome?.copy(repair = repair().copy(inputTokenConfidence = "partial_observation")))
        assertNull(benchmarkMeasuredTokenTotal(listOf(partial), input = true))
        assertEquals(17L, benchmarkMeasuredTokenTotal(listOf(partial), input = false))
    }
}
