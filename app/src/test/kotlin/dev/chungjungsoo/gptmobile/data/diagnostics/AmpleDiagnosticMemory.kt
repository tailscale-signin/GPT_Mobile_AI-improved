package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.rules.ExternalResource

/**
 * Failure evidence is optional under heap pressure, and work that needs memory waits for it. Tests that
 * assert the evidence or run such work must not depend on how much garbage earlier classes left in the
 * shared test process.
 */
class AmpleDiagnosticMemory : ExternalResource() {
    override fun before() {
        IntelligenceMemoryPressure.heapObservation = { MAXIMUM to MAXIMUM }
        JavaHeapWorkGate.headroomObservation = { MAXIMUM }
    }

    override fun after() {
        IntelligenceMemoryPressure.heapObservation = IntelligenceMemoryPressure::observedHeap
        JavaHeapWorkGate.headroomObservation = JavaHeapWorkGate::observedHeadroom
    }

    private companion object {
        const val MAXIMUM = 512L * 1024 * 1024
    }
}
