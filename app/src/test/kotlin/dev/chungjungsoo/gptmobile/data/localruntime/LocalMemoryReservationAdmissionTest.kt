package dev.chungjungsoo.gptmobile.data.localruntime

import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkGate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryReservationAdmissionTest {
    private val normal = DeviceHardwareState(DeviceThermalState.NORMAL, 80, false, false)

    @Test fun activeJavaReservationKeepsAdmissionReceiptAndRetryDeficitIdenticalUntilRetirement() = runBlocking {
        val admission = LocalWorkloadAdmission { 0L }
        val backoff = LocalMemoryAdmissionBackoff { 0L }
        val observed = 12 * MIB
        val required = 8 * MIB
        val reserve = 2 * MIB
        JavaHeapWorkGate.run("admission-regression", minimumHeadroomBytes = MIB, estimatedAllocationBytes = 4 * MIB) {
            val estimate = LocalMemoryEstimate(required, reserve, observed, 512, javaReservedBytes = JavaHeapWorkGate.reservedBytes)
            val rejected = requireNotNull(admission.evaluate(normal, observed, required, reserve, false))
            assertEquals(LocalAdmissionReason.MEMORY, rejected.reason)
            val failure = estimate.rejection(rejected.message)
            val receipt = requireNotNull(failure.receipt)
            assertEquals(observed, receipt.availableBytes)
            assertEquals(4 * MIB, receipt.javaReservedBytes)
            assertEquals(8 * MIB, receipt.effectiveAvailableBytes)
            assertEquals(2 * MIB, receipt.shortfallBytes)
            assertEquals(estimate, failure.estimate)
            backoff.remember("unchanged-model", requireNotNull(failure.estimate))
            repeat(3) {
                val retry = requireNotNull(backoff.rejection("unchanged-model", observed))
                assertEquals(receipt.shortfallBytes, retry.receipt?.shortfallBytes)
                assertEquals(receipt.effectiveAvailableBytes, retry.receipt?.effectiveAvailableBytes)
                assertEquals(receipt.javaReservedBytes, retry.receipt?.javaReservedBytes)
            }
        }
        assertEquals(0L, JavaHeapWorkGate.reservedBytes)
        assertNull(admission.evaluate(normal, observed, required, reserve, false))
        assertNull(backoff.rejection("unchanged-model", observed))
        // Success retires the old backoff; a later deficit needs a new assessment.
        assertNull(backoff.rejection("unchanged-model", 1L))
    }

    @Test fun retryResumesAtTheSameEffectiveBoundaryAsAdmissionEvenWithJavaWorkStillActive() = runBlocking {
        val admission = LocalWorkloadAdmission { 0L }
        val backoff = LocalMemoryAdmissionBackoff { 0L }
        JavaHeapWorkGate.run("admission-boundary", minimumHeadroomBytes = MIB, estimatedAllocationBytes = 4 * MIB) {
            backoff.remember("model", LocalMemoryEstimate(8 * MIB, 2 * MIB, 12 * MIB, 512, javaReservedBytes = 4 * MIB))
            val insufficient = 14 * MIB - 1
            assertEquals(LocalAdmissionReason.MEMORY, admission.evaluate(normal, insufficient, 8 * MIB, 2 * MIB, false)?.reason)
            assertEquals(1L, backoff.rejection("model", insufficient)?.receipt?.shortfallBytes)
            assertNull(admission.evaluate(normal, 14 * MIB, 8 * MIB, 2 * MIB, false))
            assertNull(backoff.rejection("model", 14 * MIB))
            assertEquals(4 * MIB, JavaHeapWorkGate.reservedBytes)
        }
    }

    @Test fun retryReplacesThePreviousReservationSnapshotWithoutDoubleSubtractingOrClearingUnknownHeadroom() {
        val backoff = LocalMemoryAdmissionBackoff { 0L }
        backoff.remember("model", LocalMemoryEstimate(800, 150, 1_000, 512, javaReservedBytes = 100))
        assertEquals(50L, backoff.rejection("model", 1_000, javaReservedBytes = 100)?.receipt?.shortfallBytes)
        assertNull(backoff.rejection("model", null, javaReservedBytes = 0))
        val changed = requireNotNull(backoff.rejection("model", 1_000, javaReservedBytes = 200)?.receipt)
        assertEquals(150L, changed.shortfallBytes)
        assertEquals(800L, changed.effectiveAvailableBytes)
        // A retired reservation does not clear a genuine remaining native deficit.
        assertEquals(50L, backoff.rejection("model", 900, javaReservedBytes = 0)?.receipt?.shortfallBytes)
        assertNull(backoff.rejection("model", 950, javaReservedBytes = 0))
    }

    @Test fun recommendedReserveUsesEffectiveMemoryAndDoesNotRecommendAStillImpossiblePlan() {
        val estimate = LocalMemoryEstimate(4_096 * MIB, 4_096 * MIB, 6_500 * MIB, 512, javaReservedBytes = 2_000 * MIB)
        assertTrue(LocalMemoryBudget(estimate.requiredBytes, 768 * MIB, estimate.availableBytes).fitsWithReserve(768 * MIB))
        val failure = estimate.rejection("Active Java work retains its allocation.")
        assertFalse(failure.message.orEmpty().contains("Use recommended 768 MB"))
        assertTrue(failure.message.orEmpty().contains("recommendedReserveFits=false"))
        assertTrue(failure.message.orEmpty().contains("effectiveAvailableBytes=${4_500 * MIB}"))
    }

    @Test fun rawSystemAndNestedPlanObservationsStayDistinctFromEffectiveAdmissionAndSurviveExport() {
        val system = LocalSystemMemorySnapshot(1_000, 4_000, 100, false, observedAtMillis = 1)
        val plan = MemoryPlanReceipt(
            planId = "plan", artifactDigest = "artifact", runtimeRevision = "runtime", selectedBackend = "cpu",
            contextPolicy = "AUTO", contextTokens = 512, requestedContextTokens = 512, kvBytesPerToken = 1,
            kvType = "f16", geometryEvidence = "test", requestedOffloadLayers = 0, residentEngineReuse = false,
            mappedModelFileBytes = 500, components = emptyMap(), uncertaintyBasis = "test", availableBytes = 1_000,
            reserveBytes = 150, observedAtMillis = 1, observedAtElapsedMs = 1
        )
        val receipt = LocalMemoryEstimate(800, 150, 1_000, 512, systemMemory = system, memoryPlan = plan, javaReservedBytes = 100)
            .receipt("load", false)
        val restored = Json.decodeFromString<LocalAdmissionReceipt>(Json.encodeToString(receipt))
        assertEquals(receipt, restored)
        assertEquals(1_000L, restored.availableBytes)
        assertEquals(1_000L, restored.systemMemory?.availableBytes)
        assertEquals(1_000L, restored.memoryPlan?.availableBytes)
        assertEquals(900L, restored.effectiveAvailableBytes)
        assertEquals(900L, restored.memoryPlan?.effectiveAvailableBytes)
        assertEquals(100L, restored.memoryPlan?.javaReservedBytes)
        assertEquals(50L, restored.shortfallBytes)
    }

    @Test fun legacyReceiptDefaultsKeepRawMemoryAndUnknownOrExtremeReservationsNeverOverflow() {
        val legacy = """{"stage":"load","accepted":true,"requiredBytes":800,"reserveBytes":150,"availableBytes":1000,"shortfallBytes":0,"contextTokens":512,"method":"test","existingEngineResident":false}"""
        val restored = Json.decodeFromString<LocalAdmissionReceipt>(legacy)
        assertEquals(0L, restored.javaReservedBytes)
        assertEquals(1_000L, restored.effectiveAvailableBytes)
        assertNull(unreservedLocalMemoryBytes(null, Long.MAX_VALUE))
        assertEquals(0L, unreservedLocalMemoryBytes(Long.MIN_VALUE, Long.MAX_VALUE))
        assertEquals(0L, unreservedLocalMemoryBytes(100, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, unreservedLocalMemoryBytes(Long.MAX_VALUE, 0))
        assertEquals(0L, unreservedLocalMemoryBytes(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(1_000L, unreservedLocalMemoryBytes(1_000, Long.MIN_VALUE))
        assertNotNull(LocalWorkloadAdmission { 0L }.evaluate(normal, 0, 1, 0, false, javaReservedBytes = Long.MAX_VALUE))
    }

    companion object {
        private const val MIB = 1024L * 1024
    }
}
