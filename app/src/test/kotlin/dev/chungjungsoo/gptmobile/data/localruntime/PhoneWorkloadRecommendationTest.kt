package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneWorkloadRecommendationTest {
    private val key = RuntimeQualificationKey("device", "firmware", "runtime", "dispatch", "artifact", "cpu", contextTokens = 2048, samplerIdentity = "fixed")
    private val gpu = key.copy(backend = "gpu")
    private fun plan(key: RuntimeQualificationKey) = LocalExecutionPlan(key.backend, key.artifactDigest, key.runtimeIdentity, key.backend, contextTokens = key.contextTokens, tokenizerTemplateIdentity = "template")
    private fun trial(key: RuntimeQualificationKey) = RuntimeTrial(key.backend, key, plan(key), 1, true, durationMs = 30_000, sustained = true)
    private fun result(key: RuntimeQualificationKey, first: Long, rate: Double, energy: Double?) = RuntimeQualificationResult(
        key, plan(key), QualificationStatus.QUALIFIED, listOf(key.backend), completedRuns = 1, p95FirstVisibleMs = first,
        sustainedMedianDecodeTokensPerSecond = rate, energyPerToken = energy, actualBackendConfirmed = true, qualityEquivalent = true
    )
    private val cpuResult get() = result(key, 100, 10.0, 1.0)
    private val gpuResult get() = result(gpu, 200, 50.0, 3.0)
    private fun recommend(workload: OptimizationWorkload, results: List<RuntimeQualificationResult> = listOf(cpuResult, gpuResult), trials: List<RuntimeTrial> = listOf(trial(key), trial(gpu)), keys: List<RuntimeQualificationKey> = listOf(key, gpu)) = phoneWorkloadRecommendation(workload, keys, trials, results)

    @Test fun workloadsChooseDifferentQualifiedConfigurationsWithoutChangingTheInputs() {
        assertEquals("cpu", recommend(OptimizationWorkload.FAST_CONVERSATION).selected?.plan?.id)
        assertEquals("gpu", recommend(OptimizationWorkload.LONG_REPLIES).selected?.plan?.id)
        assertEquals("cpu", recommend(OptimizationWorkload.BATTERY).selected?.plan?.id)
        assertEquals("gpu", recommend(OptimizationWorkload.BALANCED).selected?.plan?.id)
        assertEquals("cpu", key.backend)
    }

    @Test fun missingEnergyCannotBecomeFreeEnergyOrABalancedRecommendation() {
        for (energy in listOf(null, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            val results = listOf(cpuResult, gpuResult.copy(energyPerToken = energy))
            for (workload in listOf(OptimizationWorkload.BATTERY, OptimizationWorkload.BALANCED)) {
                val recommendation = recommend(workload, results)
                assertNull(recommendation.selected)
                assertTrue(recommendation.exclusions.values.any { "energy" in it })
            }
        }
    }

    @Test fun fasterUnqualifiedOrForeignEvidenceCannotWin() {
        val unsafe = listOf(
            gpuResult.copy(status = QualificationStatus.MEASURED),
            gpuResult.copy(actualBackendConfirmed = false),
            gpuResult.copy(qualityEquivalent = false),
            gpuResult.copy(sourceRunIds = listOf("missing")),
            gpuResult.copy(sourceRunIds = listOf("gpu", "gpu")),
            gpuResult.copy(plan = plan(gpu).copy(artifactDigest = "other"))
        )
        for (result in unsafe) assertNull(recommend(OptimizationWorkload.LONG_REPLIES, listOf(cpuResult, result)).selected)
        assertNull(recommend(OptimizationWorkload.LONG_REPLIES, trials = listOf(trial(key), trial(gpu).copy(historical = true))).selected)
        assertNull(recommend(OptimizationWorkload.LONG_REPLIES, trials = listOf(trial(key), trial(gpu).copy(finished = false))).selected)
        assertNull(recommend(OptimizationWorkload.LONG_REPLIES, trials = listOf(trial(key), trial(gpu), trial(gpu).copy(durationMs = 5))).selected)
    }

    @Test fun explicitReviewCannotBeBroadenedByASavedFasterProcessor() {
        val recommendation = recommend(OptimizationWorkload.LONG_REPLIES, keys = listOf(key))
        assertNull(recommendation.selected)
        assertEquals(1, recommendation.comparablePlans)
    }

    @Test fun differentSamplerAndRuntimeCannotShareAComparison() {
        for (other in listOf(gpu.copy(samplerIdentity = "native_default"), gpu.copy(runtimeIdentity = "other"), gpu.copy(deviceIdentity = "other"), gpu.copy(firmwareDigest = "other"), gpu.copy(contextTokens = 4096))) {
            val recommendation = recommend(OptimizationWorkload.LONG_REPLIES, listOf(cpuResult, result(other, 10, 100.0, .1)), listOf(trial(key), trial(other)), listOf(key, other))
            assertNull(recommendation.selected)
            assertTrue(recommendation.exclusions.values.any { "sampler" in it })
        }
    }

    @Test fun sustainedRankingRequiresSustainedSourceRunsEvenWithASavedSummary() {
        assertNull(recommend(OptimizationWorkload.LONG_REPLIES, trials = listOf(trial(key), trial(gpu).copy(sustained = false))).selected)
        assertEquals("cpu", recommend(OptimizationWorkload.FAST_CONVERSATION, trials = listOf(trial(key).copy(sustained = false), trial(gpu).copy(sustained = false))).selected?.plan?.id)
    }

    @Test fun aNewerFailedQualificationCannotBorrowAnOlderPass() {
        val stale = gpuResult.copy(measuredAt = 1)
        val revoked = gpuResult.copy(status = QualificationStatus.QUARANTINED, measuredAt = 2)
        assertNull(recommend(OptimizationWorkload.LONG_REPLIES, listOf(cpuResult, stale, revoked)).selected)
    }

    @Test fun anOtherwiseQualifiedConversationTemplateCannotBorrowAnotherTemplatesMeasurements() {
        val other = plan(gpu).copy(tokenizerTemplateIdentity = "other-template")
        val recommendation = recommend(OptimizationWorkload.LONG_REPLIES, listOf(cpuResult, gpuResult.copy(plan = other)), listOf(trial(key), trial(gpu).copy(plan = other)))
        assertNull(recommendation.selected)
        assertTrue(recommendation.exclusions.values.any { "template" in it })
    }
}
