package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.rules.ExternalResource

/**
 * Failure evidence is optional under heap pressure. Tests that assert it must not depend on how much
 * garbage earlier classes left in the shared test process.
 */
class AmpleDiagnosticMemory : ExternalResource() {
    override fun before() {
        IntelligenceMemoryPressure.heapObservation = { MAXIMUM to MAXIMUM }
    }

    override fun after() {
        IntelligenceMemoryPressure.heapObservation = IntelligenceMemoryPressure::observedHeap
    }

    private companion object {
        const val MAXIMUM = 512L * 1024 * 1024
    }
}
