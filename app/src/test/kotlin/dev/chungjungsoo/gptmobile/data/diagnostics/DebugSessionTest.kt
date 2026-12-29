package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import dev.chungjungsoo.gptmobile.data.backup.RestorePhase
import dev.chungjungsoo.gptmobile.data.backup.RestoreProgress
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DebugSessionTest {
    @Before @After
    fun resetSession() {
        AppLogRecorder.setPrivateSession("test", false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(false)
    }

    @Test fun debugOnlyHistoryIsBoundedAndCannotReappearAfterClearPrivacyOrRetoggle() {
        assertNull(BackupTrace.begin(BackupAction.PREVIEW))
        LocalDiagnosticsPolicy.setEnabled(true)
        repeat(24) { BackupTrace.begin(BackupAction.PREVIEW)?.finish(BackupSignal.SUCCEEDED) }
        assertEquals(32, DebugSession.snapshot().backups.size)
        assertFalse(AppLogRecorder.enabled.value)
        for (revoke in listOf<() -> Unit>(
            { IssueReportIncidents.clearRecent() },
            {
                LocalDiagnosticsPolicy.setEnabled(false)
                LocalDiagnosticsPolicy.setEnabled(true)
            },
            {
                AppLogRecorder.setPrivateSession("test", true)
                assertNull(BackupTrace.begin(BackupAction.OPEN))
                AppLogRecorder.setPrivateSession("test", false)
            }
        )) {
            val trace = requireNotNull(BackupTrace.begin(BackupAction.RESTORE))
            trace.progress(RestoreProgress(RestorePhase.APPLYING, rowsCopied = 50))
            assertEquals(50L, DebugSession.snapshot().backups.first().rows)
            revoke()
            trace.finish(BackupSignal.SUCCEEDED)
            assertTrue(DebugSession.snapshot().backups.isEmpty())
        }
    }

    @Test fun eventCountsAreLocalAndScopedToKnownFeatures() {
        LocalDiagnosticsPolicy.setEnabled(true)
        for (tag in listOf("Application", "VoiceTiming", "Send", "Gateway", "Research", "LocalImport")) {
            IssueReportIncidents.log(tag, "W", false)
        }
        IssueReportIncidents.log("private string", "W", false)
        val snapshot = DebugSession.snapshot()
        assertEquals(6, snapshot.areas.size)
        assertTrue(snapshot.areas.values.all { it == DebugSession.Counts(1, 1, 0) })
        AppLogRecorder.setPrivateSession("test", true)
        AppLogRecorder.setPrivateSession("test", false)
        assertTrue(DebugSession.snapshot().areas.values.all { it.observed == 0L })
    }

    @Test fun trackingAloneRetainsTypedPublicEventsAndDoesNotPopulateDebugHistory() {
        AppLogRecorder.setEnabled(true)
        val trace = requireNotNull(BackupTrace.begin(BackupAction.RESTORE))
        trace.progress(RestoreProgress(RestorePhase.WAITING))
        trace.quiet()
        assertTrue(DebugSession.snapshot().backups.isEmpty())
        @Suppress("UNCHECKED_CAST")
        val queue = AppLogRecorder.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(AppLogRecorder) as BoundedDiagnosticPendingQueue<Pair<Long, AppLogEntry>>
        val entries = queue.snapshot().map { it.second }.filter { it.tag == "BackupRestore" }
        assertEquals(3, entries.size)
        assertNotNull(parseStructuredDiagnosticEvent(entries.last().message))
        assertTrue(entries.any { it.level == "W" && it.message.contains("WAITING") })
        AppLogRecorder.setEnabled(false)
        AppLogRecorder.setEnabled(true)
        trace.finish(BackupSignal.SUCCEEDED)
        assertTrue(queue.snapshot().none { it.second.tag == "BackupRestore" })
    }

    @Test fun delayedStartupAndFailedSavesCannotOverrideExplicitConsent() = runTest {
        val ready = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val delayed = launch {
            LocalDiagnosticsPolicy.initialize {
                ready.complete(Unit)
                release.await()
                true
            }
        }
        ready.await()
        LocalDiagnosticsPolicy.update(false) {}
        release.complete(Unit)
        delayed.join()
        assertTrue(runCatching { LocalDiagnosticsPolicy.update(true) { throw IOException("disk") } }.isFailure)
        assertFalse(LocalDiagnosticsPolicy.enabled)
    }
}
