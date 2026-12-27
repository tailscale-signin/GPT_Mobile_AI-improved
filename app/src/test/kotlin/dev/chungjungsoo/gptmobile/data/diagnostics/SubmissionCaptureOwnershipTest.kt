package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubmissionCaptureOwnershipTest {
    private val owner = "submission-capture-test"

    @Before
    @After
    fun reset() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(false)
        IssueReportIncidents.clearRecent()
    }

    @Suppress("UNCHECKED_CAST")
    private fun pending(tag: String): List<AppLogEntry> {
        val queue = AppLogRecorder.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(AppLogRecorder) as BoundedDiagnosticPendingQueue<Pair<Long, AppLogEntry>>
        return queue.snapshot().map { it.second }.filter { it.tag == tag }
    }

    @Test fun attemptsFromOtherCapturesCannotPublishEvenThroughAQueueResume() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val untracked = SendAttemptTrace("untracked")
        assertTrue(pending("Send").isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().any { " I chat" in it })
        AppLogRecorder.setEnabled(true)
        val beforeRestart = SendAttemptTrace("before-restart")
        AppLogRecorder.setEnabled(false)
        AppLogRecorder.setEnabled(true)
        IssueReportIncidents.clearRecent()
        for (old in listOf(untracked, beforeRestart)) {
            old.stage(SendAttemptTrace.Stage.MODEL_CHECK)
            old.finish("SESSION_QUEUED")
            old.queuedContinuation().accepted(listOf("old-run"), 1, 2)
        }
        assertTrue(pending("Send").isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
        SendAttemptTrace("fresh").accepted(listOf("fresh-run"), 3, 4)
        val events = pending("Send").map { requireNotNull(parseStructuredDiagnosticEvent(it.message)) }
        assertEquals(listOf("SEND_TAPPED", "SEND_DURABLY_ACCEPTED", "SEND_SUBMISSION_OUTCOME"), events.map { it.name })
        assertEquals(JsonPrimitive(false), events[1].fields["dispatched"])
        assertEquals(JsonPrimitive("fresh-run"), events[1].fields["runId"])
    }

    @Test fun rapidDebugToggleExpiresUntrackedSubmissionsAndTheirQueueContinuations() {
        val disabled = SendAttemptTrace("disabled")
        LocalDiagnosticsPolicy.setEnabled(true)
        val before = SendAttemptTrace("before")
        LocalDiagnosticsPolicy.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(true)
        // Do not clear the log here. Clearing would itself expire the old origin.
        val prior = IssueReportIncidents.recentEvents().size
        disabled.finish("REJECTED")
        before.queuedContinuation().finish("REJECTED")
        assertEquals(prior, IssueReportIncidents.recentEvents().size)
        SendAttemptTrace("fresh")
        assertEquals(prior + 1, IssueReportIncidents.recentEvents().size)
        assertTrue(pending("Send").isEmpty())
    }

    @Test fun enteringPrivacyFencesInFlightAndPrivateWorkWithoutCancellingIt() = runBlocking {
        AppLogRecorder.setEnabled(true)
        val callbacks = mutableListOf<String>()
        val before = SendAttemptTrace("before", onOutcome = callbacks::add)
        val result = timedDatabaseOperation("memory.source_load") {
            AppLogRecorder.setPrivateSession(owner, true)
            val inside = SendAttemptTrace("inside", onOutcome = callbacks::add)
            AppLogRecorder.setPrivateSession(owner, false)
            before.finish("PREPARATION_FAILED")
            inside.finish("QUEUE_SAVE_FAILED")
            42
        }
        assertEquals(42, result)
        assertEquals(listOf("PREPARATION_FAILED", "QUEUE_SAVE_FAILED"), callbacks)
        assertTrue(pending("Send").isEmpty())
        assertTrue(pending("Database").isEmpty())
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
    }

    @Test fun databaseErrorsAreTypedAndRethrownWithoutLeakingTheirContents() = runBlocking {
        AppLogRecorder.setEnabled(true)
        for (error in listOf(IllegalStateException("secret SQL"), CancellationException("secret SQL"))) {
            val thrown = runCatching { timedDatabaseOperation<Unit>("memory.source_load") { throw error } }.exceptionOrNull()
            assertSame(error, thrown)
        }
        val events = pending("Database").map { requireNotNull(parseStructuredDiagnosticEvent(it.message)) }
        assertEquals(listOf(JsonPrimitive("FAILED"), JsonPrimitive("CANCELLED")), events.map { it.fields["outcome"] })
        assertTrue(events.all { it.name == "DAO_TIMING" && it.fields["operation"] == JsonPrimitive("memory.source_load") })
        assertFalse(events.any { "secret SQL" in it.summary() })
    }
}
