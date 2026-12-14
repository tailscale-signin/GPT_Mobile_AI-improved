package dev.chungjungsoo.gptmobile.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticFatalFailureHandlerTest {
    @Test fun fatalAllocatorFailureUsesOnlyMinimalMarkerAndOriginalPlatformTermination() {
        val original = OutOfMemoryError("injected only; no device reproduction")
        val delivered = mutableListOf<Throwable>()
        var reports = 0
        var markers = 0
        val handler = DiagnosticFatalFailureHandler({ _, error -> delivered.add(error) }, { _, _ -> reports++ }, { markers++ })
        handler.uncaughtException(Thread.currentThread(), original)
        assertEquals(0, reports)
        assertEquals(1, markers)
        assertTrue(handler.fatalObserved)
        assertSame(original, delivered.single())
    }

    @Test fun fatalFailureWhileReportingNeverReplacesTheOriginalFailure() {
        val original = IllegalStateException("original operational failure")
        var delivered: Throwable? = null
        var markers = 0
        val handler = DiagnosticFatalFailureHandler({ _, error -> delivered = error }, { _, _ -> throw OutOfMemoryError() }, { markers++ })
        handler.uncaughtException(Thread.currentThread(), original)
        assertEquals(1, markers)
        assertSame(original, delivered)
    }

    @Test fun wrappedFatalBypassesNormalReportingAndEmergencyCallbackFailureStillDelegates() {
        val original = IllegalStateException("wrapper", OutOfMemoryError())
        var delivered: Throwable? = null
        val handler = DiagnosticFatalFailureHandler({ _, error -> delivered = error }, { _, _ -> error("must not report") }, { throw IllegalStateException("marker failure") })
        handler.uncaughtException(Thread.currentThread(), original)
        assertTrue(handler.fatalObserved)
        assertSame(original, delivered)
    }

    @Test fun recursiveReporterCannotReenterNormalReporting() {
        val original = IllegalStateException("original")
        val nested = IllegalStateException("nested")
        val delivered = mutableListOf<Throwable>()
        var reports = 0
        lateinit var handler: DiagnosticFatalFailureHandler
        handler = DiagnosticFatalFailureHandler({ _, error -> delivered.add(error) }, { thread, _ ->
            reports++
            handler.uncaughtException(thread, nested)
        }, {})
        handler.uncaughtException(Thread.currentThread(), original)
        assertEquals(1, reports)
        assertEquals(listOf(nested, original), delivered)
    }
}
