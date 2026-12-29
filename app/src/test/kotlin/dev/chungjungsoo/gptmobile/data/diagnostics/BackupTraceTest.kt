package dev.chungjungsoo.gptmobile.data.diagnostics

import dev.chungjungsoo.gptmobile.data.backup.BackupFailure
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import dev.chungjungsoo.gptmobile.data.backup.backupFailureKind
import dev.chungjungsoo.gptmobile.data.backup.restoreStep
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupTraceTest {
    @Test fun burstsAreSampledButTransitionsAndTheTerminalRowCountSurvive() {
        var time = 100L
        val events = mutableListOf<BackupObservation>()
        val trace = BackupTrace(BackupAction.RESTORE, { time }, events::add)
        time += 800
        trace.progress(RestoreProgress(RestorePhase.WAITING))
        time += 15_000
        trace.quiet()
        time += 500
        repeat(20_000) { trace.progress(RestoreProgress(RestorePhase.APPLYING, rowsCopied = it + 1L)) }
        time += 16_000
        trace.progress(RestoreProgress(RestorePhase.APPLYING, rowsCopied = 20_001))
        trace.progress(RestoreProgress(RestorePhase.ROLLING_BACK))
        trace.finish(BackupSignal.FAILED, BackupFailure.DATABASE)
        trace.finish(BackupSignal.SUCCEEDED)
        trace.written(12)
        trace.quiet()
        assertEquals(listOf("STARTED", "PHASE", "QUIET", "PHASE", "PROGRESS", "PHASE", "FAILED"), events.map { it.signal.name })
        assertEquals(15_000L, events[2].phaseMs)
        assertEquals(32_300L, events.last().elapsedMs)
        assertEquals(20_001L, events.last().fields()["rows_copied"])
        assertEquals("DATABASE", events.last().fields()["failure_kind"])
        assertEquals("ROLLING_BACK", events.last().stage)
        assertEquals(1, events.map { it.sequence }.distinct().size)
    }

    @Test fun exportPreparationAndAnUnresponsiveDestinationAreDistinct() {
        val events = mutableListOf<BackupObservation>()
        val trace = BackupTrace(BackupAction.EXPORT, { 0L }, events::add)
        trace.quiet()
        trace.written(0L)
        trace.written(8192)
        trace.finish(BackupSignal.TIMED_OUT, BackupFailure.TIMEOUT)
        trace.finish(BackupSignal.CANCELLED)
        assertEquals(listOf("PREPARING", "PREPARING", "WRITING", "WRITING"), events.map { it.stage })
        assertEquals(8192L, events.last().bytes)
        assertEquals(BackupSignal.TIMED_OUT, events.last().signal)
    }

    @Test fun typedFailuresNeverIncludeProviderStringsAndSinkFailuresCannotChangeTheResult() {
        val error = IOException("content://provider/secret-name?password=private")
        val events = mutableListOf<BackupObservation>()
        val trace = BackupTrace(BackupAction.PREVIEW, { 0L }) {
            events.add(it)
            throw IOException("sink unavailable")
        }
        trace.finish(BackupSignal.FAILED, backupFailureKind(error))
        assertEquals("IO", events.last().fields()["failure_kind"])
        assertFalse(events.any { "private" in it.fields().toString() || "provider" in it.fields().toString() })
        assertEquals(BackupFailure.ARCHIVE, backupFailureKind(java.io.EOFException()))
        assertEquals(BackupFailure.AUTHENTICATION, backupFailureKind(javax.crypto.AEADBadTagException()))
        assertEquals(BackupFailure.ACCESS, backupFailureKind(SecurityException()))
    }

    @Test fun storeDeadlineIsDistinguishableAndParentCancellationSurvives() = runTest {
        val timeout = runCatching { restoreStep("timeout", 10) { awaitCancellation() } }.exceptionOrNull()
        assertTrue(timeout is IllegalStateException)
        assertEquals(BackupFailure.TIMEOUT, backupFailureKind(timeout as Exception))
        val cancel = CancellationException()
        assertSame(cancel, runCatching { traceBackupStep(BackupAction.PROFILES) { throw cancel } }.exceptionOrNull())
    }
}
