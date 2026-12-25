package dev.chungjungsoo.gptmobile.data.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticPreparationAdmissionTest {
    @Test fun exportWaitsForAnExistingSourceLeaseAndPreventsNewHydration() = runBlocking {
        val source = requireNotNull(DiagnosticExportGate.tryPreparation())
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val export = async(start = CoroutineStart.UNDISPATCHED) {
            DiagnosticExportGate.run {
                entered.complete(Unit)
                finish.await()
            }
        }
        try {
            assertTrue(DiagnosticExportGate.isActive)
            assertFalse(entered.isCompleted)
            assertNull(DiagnosticExportGate.tryPreparation())
            source.close()
            entered.await()
            assertNull(DiagnosticExportGate.tryPreparation())
            finish.complete(Unit)
            export.await()
            assertFalse(DiagnosticExportGate.isActive)
            DiagnosticExportGate.tryPreparation().use { assertNotNull(it) }
        } finally {
            source.close()
            export.cancelAndJoin()
        }
    }

    @Test fun cancelledWaitingExportReleasesItsReservationWithoutStealingTheSourceLease() = runBlocking {
        requireNotNull(DiagnosticExportGate.tryPreparation()).use {
            val export = async(start = CoroutineStart.UNDISPATCHED) { DiagnosticExportGate.run { error("Source lease still held") } }
            assertTrue(DiagnosticExportGate.isActive)
            export.cancelAndJoin()
            assertFalse(DiagnosticExportGate.isActive)
            assertTrue(runCatching { DiagnosticExportGate.acquire() }.exceptionOrNull() is DiagnosticExportBusy)
        }
        DiagnosticExportGate.run { assertTrue(DiagnosticExportGate.isActive) }
        assertFalse(DiagnosticExportGate.isActive)
    }

    @Test fun existingParserAndExportUseTheSameHeapCapacity() = runBlocking {
        val parsing = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val parser = async {
            JavaHeapWorkGate.run("existing_parser", minimumHeadroomBytes = 1024 * 1024) {
                parsing.complete(Unit)
                finish.await()
            }
        }
        parsing.await()
        var captured = false
        val export = async(start = CoroutineStart.UNDISPATCHED) {
            DiagnosticExportGate.run {
                assertTrue(JavaHeapWorkGate.activeOperations.contains("diagnostic_export"))
                assertFalse(JavaHeapWorkGate.activeOperations.contains("existing_parser"))
                captured = true
            }
        }
        try {
            assertFalse(captured)
            finish.complete(Unit)
            parser.await()
            export.await()
            assertTrue(captured)
        } finally {
            finish.complete(Unit)
            parser.cancelAndJoin()
            export.cancelAndJoin()
        }
    }

    @Test fun nestedCaptureKeepsTheSharedLeaseUntilTheOuterPreparationFinishes() = runBlocking {
        DiagnosticExportGate.run {
            DiagnosticExportGate.run { assertNull(DiagnosticExportGate.tryPreparation()) }
            assertTrue(DiagnosticExportGate.isActive)
            assertTrue(runCatching { DiagnosticExportGate.acquire() }.exceptionOrNull() is DiagnosticExportBusy)
        }
        DiagnosticExportGate.tryPreparation().use { assertNotNull(it) }
    }

    @Test fun nestedSourceReaderReusesAnAdmittedLeaseAndExportNeverGrantsSourceHydration() = runBlocking {
        requireNotNull(DiagnosticExportGate.tryPreparation()).use { lease ->
            lease.run { assertEquals("retained", DiagnosticExportGate.prepareSource { "retained" }) }
        }
        DiagnosticExportGate.run { assertNull(DiagnosticExportGate.prepareSource { error("Capture cannot grant hydration") }) }
    }

    @Test fun optionalPreparationResumesOnlyAfterHeapHeadroomRecovers() {
        val policy = IntelligencePreparationMemory()
        fun memory(headroomMiB: Long) = DiagnosticExportMemory(0, 256 * MIB, 256 * MIB, (256 - headroomMiB) * MIB, headroomMiB * MIB)
        assertTrue(policy.available(memory(64)))
        assertFalse(policy.available(memory(31)))
        assertFalse(policy.available(memory(33)))
        assertFalse(policy.available(memory(47)))
        assertTrue(policy.available(memory(48)))
        assertTrue(policy.available(memory(33)))
        assertFalse(policy.available(memory(1)))
    }

    companion object {
        private const val MIB = 1024L * 1024
    }
}
