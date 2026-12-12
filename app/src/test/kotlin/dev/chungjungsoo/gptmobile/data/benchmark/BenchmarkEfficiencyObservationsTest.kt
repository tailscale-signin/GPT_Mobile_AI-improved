package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkEfficiencyObservationsTest {
    private fun workflow() = BenchmarkSample(
        "workflow", "Workflow", "tools", BenchmarkOutcome.FAILED,
        inputTokens = 120, outputTokens = 60, inputTokenConfidence = "final_reported", outputTokenConfidence = "final_reported",
        reasoningTokens = 40, requestDispatched = true, terminalReceived = true,
        toolAssessment = BenchmarkToolAssessment(
            true, true, true, true, false, true, null, true, 5, 5, 0,
            workflowCompleted = true, firstPassWorkflowCompleted = false, additionalCalls = 2, verifiedSteps = 3, requiredSteps = 3
        )
    )

    @Test fun workflowEfficiencyCountsVerifiedStepsAndDoesNotAddReasoningTwice() {
        val result = benchmarkEfficiencyObservations(listOf(workflow()))
        assertEquals(1, result.firstPassObserved)
        assertEquals(0, result.firstPassPassed)
        assertEquals(2L, result.additionalCalls)
        assertEquals(3L, result.verifiedSteps)
        assertEquals(40.0, result.inputTokensPerVerifiedStep)
        assertEquals(20.0, result.outputTokensPerVerifiedStep)
        val incomplete = benchmarkEfficiencyObservations(listOf(workflow().copy(outputTokenConfidence = "unknown")))
        assertNull(incomplete.outputTokensPerVerifiedStep)
    }

    @Test fun invalidFastAnswerCannotWinQualifiedThroughputAndSmallSamplesStayDescriptive() {
        val invalid = BenchmarkSample("invalid", "Invalid", "speed", BenchmarkOutcome.FAILED, firstTextMs = 1, lastTextMs = 2, chunks = 2, referenceDecodeTokens = 150, timingEligible = false)
        val valid = invalid.copy(testId = "valid", outcome = BenchmarkOutcome.PASSED, firstTextMs = 0, lastTextMs = 1_000, referenceDecodeTokens = 100, timingEligible = true)
        val one = benchmarkEfficiencyObservations(listOf(invalid, valid))
        assertEquals(2, one.rawSpeedCases)
        assertEquals(1, one.qualifiedSpeedCases)
        assertNull(one.qualifiedReferenceSpeedMedian)
        val repeated = benchmarkEfficiencyObservations(listOf(invalid, valid, valid.copy(testId = "second"), valid.copy(testId = "third")))
        assertEquals(100.0, repeated.qualifiedReferenceSpeedMedian)
    }

    @Test fun qualifiedSpeedCountRequiresAnActualNoncontradictoryStreamingMeasurement() {
        val valid = BenchmarkSample(
            "valid", "Valid", "speed", BenchmarkOutcome.PASSED,
            firstTextMs = 0, lastTextMs = 1_000, chunks = 2,
            referenceDecodeTokens = 100, timingEligible = true, terminalReceived = true
        )
        val invalid = listOf(
            valid.copy(firstTextMs = null),
            valid.copy(lastTextMs = null),
            valid.copy(firstTextMs = -1),
            valid.copy(lastTextMs = 0),
            valid.copy(chunks = 1),
            valid.copy(referenceDecodeTokens = 0),
            valid.copy(terminalReceived = false),
            valid.copy(dispositionOnly = true),
            valid.copy(throughputExclusion = "Insufficient timing evidence")
        ).mapIndexed { index, sample -> sample.copy(testId = "invalid-$index") }
        val result = benchmarkEfficiencyObservations(invalid + valid)
        assertEquals(10, result.rawSpeedCases)
        assertEquals(1, result.qualifiedSpeedCases)
        assertNull(result.qualifiedReferenceSpeedMedian)
        val repeated = benchmarkEfficiencyObservations(invalid + listOf(valid, valid.copy(testId = "second"), valid.copy(testId = "third")))
        assertEquals(3, repeated.qualifiedSpeedCases)
        assertEquals(100.0, repeated.qualifiedReferenceSpeedMedian)
    }

    @Test fun fixturePassNeverBecomesProductionOrDeviceQualification() {
        val run = BenchmarkRun(
            "run", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 100,
            executionPolicy = BenchmarkExecutionPolicy.INTELLIGENT_EXECUTION_V1,
            installedApkSetSha256 = "a".repeat(64), samples = listOf(workflow().copy(outcome = BenchmarkOutcome.PASSED, evidenceScope = "OFFLINE_ENGINEERING_SIMULATION"))
        )
        val scope = benchmarkEvidenceScopes(run)
        assertEquals(1, scope.assistedFixtureCases)
        assertEquals(0, scope.rawModelFixtureCases)
        assertEquals(0, scope.productionOrchestrationCases)
        assertEquals(0, scope.verifiedProductionTasks)
        assertEquals(0, scope.deviceExecutionProvenCases)
        assertEquals("NOT_ESTABLISHED_BY_FIXTURE_RESULTS", scope.releaseQualification)
        assertEquals("a".repeat(64), scope.installedApkSetSha256)
    }
}
