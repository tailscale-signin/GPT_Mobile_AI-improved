package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkScorePopulationTest {
    private fun run(samples: List<BenchmarkSample>) = BenchmarkRun("run", "profile", "profile", "provider", "model", "config", false, BenchmarkMode.STANDARD, 0, samples = samples, plannedTrials = samples.size)

    @Test fun completedEngineeringAndBasicToolScoresHaveDifferentExplicitDenominators() {
        val completed = BenchmarkToolAssessment(false, true, true, true, true, true, null, false, 4, 3, 0, workflowCompleted = true, strictContractPassed = false)
        val engineering = (1..7).map { index -> BenchmarkSample("engineering-$index", "Engineering", "tools", BenchmarkOutcome.FAILED, terminalReceived = true, workload = GitHubEngineeringBenchmarkSuite.WORKLOAD, toolAssessment = completed) }
        val basic = (1..5).map { index -> BenchmarkSample("basic-$index", "Basic", "tools", BenchmarkOutcome.PASSED, terminalReceived = true) }
        val warmup = BenchmarkSample("warmup", "Warmup", "speed", BenchmarkOutcome.PASSED, warmup = true, terminalReceived = true)
        val population = benchmarkScorePopulation(run(engineering + basic + warmup))
        assertEquals(5, population.strictPassed)
        assertEquals(12, population.strictObservedCases)
        assertEquals(12, population.plannedNonWarmupCases)
        assertEquals(1, population.excludedWarmups)
        assertEquals(0, population.engineeringStrictPassed)
        assertEquals(7, population.engineeringStrictObserved)
        assertEquals(7, population.engineeringWorkflowsCompleted)
        assertEquals(7, population.engineeringWorkflowsObserved)
        assertEquals(5, population.basicToolCategoryPlanned)
        assertEquals(100, population.weightsPercent.values.sum())
        assertTrue(benchmarkCategoryPopulation(UnifiedBenchmarkCategory.TOOLS).startsWith("5 basic tool cases"))
    }

    @Test fun missingWorkflowAndDuplicateCaseEvidenceDoNotBecomeIndependentPasses() {
        val unobserved = BenchmarkSample("unknown", "Unknown", "tools", BenchmarkOutcome.ERROR, workload = GitHubEngineeringBenchmarkSuite.WORKLOAD)
        val duplicated = BenchmarkSample("duplicate", "Duplicate", "task", BenchmarkOutcome.PASSED, terminalReceived = true)
        val population = benchmarkScorePopulation(run(listOf(unobserved, duplicated, duplicated)))
        assertEquals(0, population.strictObservedCases)
        assertEquals(1, population.engineeringWorkflowUnknown)
        assertEquals(0, population.engineeringWorkflowsObserved)
        assertEquals(1, population.excludedDuplicateCaseIds)
        assertNull(population.plannedNonWarmupCases)
    }
}
