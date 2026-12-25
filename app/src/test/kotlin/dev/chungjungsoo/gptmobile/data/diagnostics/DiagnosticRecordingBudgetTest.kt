package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticRecordingBudgetTest {
    @Test fun exhaustedHeapSkipsAllDiagnosticAllocation() {
        var calls = 0
        assertFalse(DiagnosticRecordingBudget.attempt(headroomBytes = 0) { calls++ })
        assertFalse(DiagnosticRecordingBudget.attempt(headroomBytes = 4L * 1024 * 1024 - 1) { calls++ })
        assertEquals(0, calls)
    }

    @Test fun admittedDiagnosticOomCannotEscapeOrRetryTheOriginalMessage() {
        var calls = 0
        val safe = DiagnosticRecordingBudget.attempt(headroomBytes = 64L * 1024 * 1024) {
            calls++
            throw OutOfMemoryError("synthetic diagnostic allocation failure")
        }
        assertFalse(safe)
        assertEquals(1, calls)
        assertTrue(DiagnosticRecordingBudget.attempt(headroomBytes = 64L * 1024 * 1024) { calls++ })
        assertEquals(2, calls)
    }

    @Test fun ordinaryFailuresKeepTheirOriginalIdentity() {
        val failure = IllegalStateException("synthetic diagnostic invariant failure")
        val caught = runCatching {
            DiagnosticRecordingBudget.attempt(headroomBytes = 64L * 1024 * 1024) { throw failure }
        }.exceptionOrNull()
        assertSame(failure, caught)
    }
}
