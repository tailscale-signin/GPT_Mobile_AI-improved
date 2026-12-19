package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IssueReportBatchDeliveryTest {
    @get:Rule val files = TemporaryFolder()
    private fun batch() = IssueReportBatch.snapshot(
        List(12) { IssueReport(UUID.randomUUID().toString(), "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "chat", errorCode = "NETWORK_TIMEOUT") },
        1_800_000_000_000
    )

    @Test fun fullBatchAndExactApprovedBytesSurviveRestartAsOneOutboxEntry() {
        val outboxDirectory = files.newFolder()
        val snapshot = batch()
        val outbox = IssueReportOutbox(outboxDirectory)
        val route = IssueReportRoute(IssueReportRoute.Kind.GITHUB, connectionUid = "connection", accountId = "11", accountLogin = "fixture")
        val saved = outbox.approve(snapshot.report, route = route, batchSnapshot = snapshot)
        outbox.dispatching(saved.reportId, route)
        val restored = requireNotNull(IssueReportOutbox(outboxDirectory).load(saved.reportId))
        assertEquals(snapshot, restored.batchSnapshot)
        assertEquals(saved.payload, restored.payload)
        assertTrue(restored.mayHaveBeenSubmitted)
        assertEquals(route, restored.route)
        assertEquals(1, outbox.entries().size)
        assertThrows(IllegalStateException::class.java) { outbox.bindRoute(saved.reportId, route.copy(connectionUid = "different")) }
        assertThrows(IllegalStateException::class.java) { outbox.dispatching(saved.reportId, route) }
        outbox.sent(saved.reportId, 42)
        assertEquals(42, IssueReportOutbox(outboxDirectory).load(saved.reportId)?.issueNumber)
    }

    @Test fun anApprovedBatchCannotBeReplacedAndOriginalEvidenceSurvivesReload() {
        val directory = files.newFolder()
        val snapshot = batch()
        val outbox = IssueReportOutbox(directory)
        outbox.approve(snapshot.report, batchSnapshot = snapshot)
        val changed = snapshot.copy(originals = snapshot.originals.dropLast(1))
        assertThrows(IllegalArgumentException::class.java) { outbox.approve(snapshot.report, batchSnapshot = changed) }
        assertNotNull(outbox.load(snapshot.report.reportId))
        assertEquals(snapshot, outbox.entries().single().batchSnapshot)
    }
}
