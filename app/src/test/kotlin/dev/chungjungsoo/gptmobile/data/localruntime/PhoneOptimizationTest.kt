package dev.chungjungsoo.gptmobile.data.localruntime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneOptimizationTest {
    private val key = RuntimeQualificationKey("device", "firmware", "runtime", "dispatch", "artifact", "gpu", contextTokens = 2048, samplerIdentity = "fixed", ggufGpuLayers = 8)
    private val plan = LocalExecutionPlan("plan", "artifact", "runtime", "gpu", contextTokens = 2048, tokenizerTemplateIdentity = "artifact")
    private val trial = RuntimeTrial("trial", key, plan, 1L, true, durationMs = 10)
    private val qualified = RuntimeQualificationResult(key, plan, QualificationStatus.QUALIFIED, sourceRunIds = listOf(trial.id), actualBackendConfirmed = true, qualityEquivalent = true)

    @Test fun explicitProcessorDoesNotBroadenWithoutComparisonConsent() {
        assertEquals(listOf("npu"), phoneOptimizationBackends("npu", setOf("cpu", "gpu", "npu"), false))
        assertEquals(listOf("npu", "cpu", "gpu"), phoneOptimizationBackends("npu", setOf("cpu", "gpu", "npu"), true))
        assertEquals(listOf("cpu"), phoneOptimizationBackends("cpu", emptySet(), false))
    }

    @Test(expected = IllegalArgumentException::class)
    fun automaticProfileRequiresExplicitComparisonOrProcessorChoice() {
        phoneOptimizationBackends("auto", setOf("auto", "cpu", "gpu"), false)
    }

    @Test(expected = IllegalArgumentException::class)
    fun undeclaredNpuCannotBecomeAComparisonCandidate() {
        phoneOptimizationBackends("npu", setOf("cpu"), false)
    }

    @Test fun boundedComparisonRepresentsEachProcessorBeforeMoreThreadTuning() {
        val selected = boundedPhoneOptimizationCandidates(listOf((1..9).map { "cpu-$it" }, listOf("gpu-1", "gpu-2"), listOf("npu-1")))
        assertEquals(8, selected.size)
        assertEquals(listOf("cpu-1", "gpu-1", "npu-1"), selected.take(3))
    }

    @Test fun anotherDeviceFirmwareArtifactOrOffloadConfigurationDoesNotQualifyThisPhone() {
        for (other in listOf(key.copy(deviceIdentity = "other"), key.copy(firmwareDigest = "new"), key.copy(artifactDigest = "new"), key.copy(ggufGpuLayers = 32), key.copy(ggufGpuLayers = null))) {
            val summary = phoneOptimizationSummary(setOf(key), listOf(trial.copy(key = other)), listOf(qualified.copy(key = other)))
            assertEquals(0, summary.completed)
            assertEquals(0, summary.qualifiedPlans)
        }
    }

    @Test fun importedOrEvictedEvidenceAndQuickMeasurementsNeverQualifyAutomaticSelection() {
        assertEquals(0, phoneOptimizationSummary(setOf(key), listOf(trial.copy(historical = true)), listOf(qualified)).qualifiedPlans)
        assertEquals(0, phoneOptimizationSummary(setOf(key), emptyList(), listOf(qualified)).qualifiedPlans)
        val measured = phoneOptimizationSummary(setOf(key), listOf(trial), listOf(qualified.copy(status = QualificationStatus.MEASURED)))
        assertEquals(1, measured.measuredPlans)
        assertEquals(0, measured.qualifiedPlans)
        assertTrue(measured.nextStep.contains("still need qualification"))
    }

    @Test fun qualifiedEvidenceRequiresConfirmedBackendQualityAndRealEnergyForBatteryAdvice() {
        assertEquals(0, phoneOptimizationSummary(setOf(key), listOf(trial), listOf(qualified.copy(actualBackendConfirmed = false))).qualifiedPlans)
        assertEquals(0, phoneOptimizationSummary(setOf(key), listOf(trial), listOf(qualified.copy(qualityEquivalent = false))).qualifiedPlans)
        assertEquals(0, phoneOptimizationSummary(setOf(key), listOf(trial), listOf(qualified.copy(energyPerToken = Double.NaN))).energyMeasuredPlans)
        val observed = phoneOptimizationSummary(setOf(key), listOf(trial), listOf(qualified.copy(energyPerToken = .1)))
        assertEquals(1, observed.qualifiedPlans)
        assertEquals(1, observed.energyMeasuredPlans)
    }
}
