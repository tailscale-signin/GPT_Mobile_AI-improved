package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.context.LlamaCapacityRepository
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppLogCaptureOwnershipTest {
    private val owner = "network-diagnostic-ownership-test"

    private fun metadata(outcome: ParsedMetadataObservation.Outcome = ParsedMetadataObservation.Outcome.CAPACITY_VALIDATED) = ParsedMetadataObservation(
        ParsedMetadataObservation.Source.LLAMA_PROPS,
        "a".repeat(64),
        outcome,
        "b".repeat(64),
        200
    )

    @Suppress("UNCHECKED_CAST")
    private fun pendingRecords(): List<AppLogEntry> {
        val queue = AppLogRecorder.javaClass.getDeclaredField("queue").apply { isAccessible = true }.get(AppLogRecorder) as BoundedDiagnosticPendingQueue<Pair<Long, AppLogEntry>>
        return queue.snapshot().map { it.second }
    }

    private fun pendingMetadata(): List<AppLogEntry> = pendingRecords().filter { it.tag == "Metadata" }

    private fun drainMetadata(epoch: Long): List<Triple<String, String, String>> {
        val coalescer = AppLogRecorder.javaClass.getDeclaredField("coalescer").apply { isAccessible = true }.get(AppLogRecorder) as DiagnosticCoalescer
        return coalescer.drain(epoch).filter { it.first == "Metadata" }
    }

    @Before fun reset() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(false)
        IssueReportIncidents.clearRecent()
    }

    @After fun release() {
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.setEnabled(false)
        LocalDiagnosticsPolicy.setEnabled(false)
        IssueReportIncidents.clearRecent()
    }

    @Test fun checkpointTransactionTimingsRespectRollbackAndCaptureEpoch() = runBlocking {
        val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
        class RollbackProbe(val marker: Any) : RuntimeException("test rollback")
        val failure = RollbackProbe(Any())
        fun observations() = pendingRecords().filter { it.tag == "Database" && it.message.startsWith("CHECKPOINT_TRANSACTION_TIMING") }
        try {
            AppLogRecorder.setEnabled(true)
            val thrown = runCatching {
                database.withMeasuredCheckpointTransaction {
                    database.openHelper.writableDatabase.execSQL("CREATE TABLE checkpoint_timing_fixture (id INTEGER)")
                    throw failure
                }
            }.exceptionOrNull()
            if (thrown !is RollbackProbe) throw AssertionError("The transaction did not propagate the rollback probe", thrown)
            assertSame(failure.marker, thrown.marker)
            val row = observations().single()
            assertTrue(row.message.contains("entryWaitNanos="))
            assertTrue(row.message.contains("bodyNanos="))
            assertFalse(row.message.contains("checkpoint_timing_fixture"))
            assertEquals(
                0,
                database.withMeasuredCheckpointTransaction {
                    val count = database.openHelper.readableDatabase.query("SELECT count(*) FROM sqlite_master WHERE name='checkpoint_timing_fixture'").use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                    AppLogRecorder.setPrivateSession(owner, true)
                    count
                }
            )
            AppLogRecorder.setPrivateSession(owner, false)
            assertTrue(observations().isEmpty())
        } finally {
            database.close()
        }
    }

    @Test fun delayedPropsRejectionCannotEnterRestartedTrackingOrItsIssueEvidence() = runBlocking {
        LocalDiagnosticsPolicy.setEnabled(true)
        AppLogRecorder.setEnabled(true)
        val requested = CompletableDeferred<Unit>()
        val respondNow = CompletableDeferred<Unit>()
        HttpClient(
            MockEngine {
                requested.complete(Unit)
                respondNow.await()
                respond("""{"error":{"code":"invalid_parameter","param":"model","message":"private-server-detail"}}""", HttpStatusCode.BadRequest)
            }
        ).use { http ->
            val repository = LlamaCapacityRepository({ http })
            val result = async { repository.discover(ProviderRequestConfig("http://127.0.0.1:29859/v1", null), "selected") }
            requested.await()
            AppLogRecorder.setEnabled(false)
            AppLogRecorder.setEnabled(true)
            IssueReportIncidents.clearRecent()
            respondNow.complete(Unit)
            assertEquals(null, result.await())
            assertTrue(pendingRecords().none { it.tag == "LocalConnection" && it.message.contains("LLAMA_METADATA_REJECTED") })
            assertTrue(IssueReportIncidents.recentEvents().none { it.contains(" W local") })
        }
    }

    @Test fun ownedRejectionPreservesUntrackedIssueEvidenceButRejectsAnExpiredOwner() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val epoch = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.recordCapturedEvent(epoch, "LocalConnection", "LLAMA_METADATA_REJECTED", mapOf("failureCode" to "METADATA_REQUEST_REJECTED", "httpStatus" to 400), "W")
        assertEquals(null, AppLogRecorder.operationCaptureEpoch())
        assertEquals(1, IssueReportIncidents.recentEvents().size)
        assertTrue(pendingRecords().isEmpty())
        AppLogRecorder.setEnabled(true)
        AppLogRecorder.setEnabled(false)
        IssueReportIncidents.clearRecent()
        AppLogRecorder.recordCapturedEvent(epoch, "LocalConnection", "LLAMA_METADATA_REJECTED", mapOf("httpStatus" to 400), "W")
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
    }

    @Test fun aRejectionOwnedBeforeOrInsidePrivacyCannotReappearAfterPrivacyEnds() {
        LocalDiagnosticsPolicy.setEnabled(true)
        val before = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.setPrivateSession(owner, true)
        val inside = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.recordCapturedEvent(inside, "LocalConnection", "LLAMA_METADATA_REJECTED", mapOf("httpStatus" to 403), "W")
        AppLogRecorder.setPrivateSession(owner, false)
        for (epoch in listOf(before, inside)) AppLogRecorder.recordCapturedEvent(epoch, "LocalConnection", "LLAMA_METADATA_REJECTED", mapOf("httpStatus" to 403), "W")
        assertTrue(IssueReportIncidents.recentEvents().isEmpty())
        assertTrue(pendingRecords().isEmpty())
    }

    @Test fun parsedMetadataFromBeforeOrInsidePrivacyCannotEnterTheNextCaptureOrItsCounts() {
        AppLogRecorder.setEnabled(true)
        val original = requireNotNull(AppLogRecorder.operationCaptureEpoch())
        repeat(2) { AppLogRecorder.recordParsedMetadata(original, metadata()) }
        assertEquals(1, pendingMetadata().size)
        AppLogRecorder.setPrivateSession(owner, true)
        val privateEpoch = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.recordParsedMetadata(privateEpoch, metadata())
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.recordParsedMetadata(original, metadata())
        AppLogRecorder.recordParsedMetadata(privateEpoch, metadata())
        assertTrue(pendingMetadata().isEmpty())
        val current = requireNotNull(AppLogRecorder.operationCaptureEpoch())
        repeat(2) { AppLogRecorder.recordParsedMetadata(current, metadata()) }
        assertEquals(1, pendingMetadata().size)
        assertTrue(drainMetadata(original).isEmpty())
        assertTrue(drainMetadata(current).single().second.contains("omittedDetailCount=1"))
    }

    @Test fun delayedParsedMetadataAndOldExportCannotCrossTrackingRestart() {
        AppLogRecorder.setEnabled(true)
        val original = requireNotNull(AppLogRecorder.operationCaptureEpoch())
        repeat(2) { AppLogRecorder.recordParsedMetadata(original, metadata()) }
        AppLogRecorder.setEnabled(false)
        AppLogRecorder.setEnabled(true)
        val current = requireNotNull(AppLogRecorder.operationCaptureEpoch())
        repeat(2) { AppLogRecorder.recordParsedMetadata(current, metadata()) }
        AppLogRecorder.recordParsedMetadata(original, metadata(ParsedMetadataObservation.Outcome.READ_FAILED))
        assertEquals(1, pendingMetadata().size)
        assertTrue(drainMetadata(original).isEmpty())
        assertTrue(drainMetadata(current).single().second.contains("omittedDetailCount=1"))
        assertTrue(drainMetadata(current).isEmpty())
    }

    @Test fun parsedFailureAndCancellationEvidenceRemainsIndividualWithoutNewIncidentRoots() {
        AppLogRecorder.setEnabled(true)
        val epoch = requireNotNull(AppLogRecorder.operationCaptureEpoch())
        repeat(2) { AppLogRecorder.recordParsedMetadata(epoch, metadata(ParsedMetadataObservation.Outcome.READ_FAILED)) }
        repeat(2) { AppLogRecorder.recordParsedMetadata(epoch, metadata(ParsedMetadataObservation.Outcome.CANCELLED)) }
        val records = pendingMetadata()
        assertEquals(4, records.size)
        assertTrue(records.all { !classifyDiagnostic(it.level, it.tag, it.message).actionable })
        assertTrue(drainMetadata(epoch).isEmpty())
    }

    @Test fun untrackedMirrorReceivesOnlySanitizedDataFromItsOwnedEpoch() {
        val records = mutableListOf<String>()
        val epoch = AppLogRecorder.diagnosticCaptureEpoch()
        assertEquals(null, AppLogRecorder.operationCaptureEpoch())
        AppLogRecorder.recordCapturedOrMirror(epoch, "NetworkHeaders", "Authorization: Bearer private-canary\nhttpStatus=200", records::add)
        assertEquals(1, records.size)
        assertFalse(records.single().contains("private-canary"))
        assertTrue(records.single().contains("httpStatus=200"))
    }

    @Test fun privateEntryAndExitInvalidateUntrackedWorkBeforeMirroringResumes() {
        val records = mutableListOf<String>()
        val earlier = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.setPrivateSession(owner, true)
        val privateEpoch = AppLogRecorder.diagnosticCaptureEpoch()
        assertTrue(privateEpoch != earlier)
        AppLogRecorder.recordCapturedOrMirror(privateEpoch, "Network", "private-window", records::add)
        AppLogRecorder.setPrivateSession(owner, false)
        AppLogRecorder.recordCapturedOrMirror(earlier, "Network", "late-old-exchange", records::add)
        AppLogRecorder.recordCapturedOrMirror(privateEpoch, "Network", "admission-raced-private-entry", records::add)
        assertTrue(records.isEmpty())
        AppLogRecorder.recordCapturedOrMirror(AppLogRecorder.diagnosticCaptureEpoch(), "Network", "new-exchange", records::add)
        assertEquals(listOf("new-exchange"), records)
    }

    @Test fun switchingTrackingModeStartsANewEpochAndDoesNotDuplicateTheMirror() {
        val records = mutableListOf<String>()
        val untracked = AppLogRecorder.diagnosticCaptureEpoch()
        AppLogRecorder.setEnabled(true)
        val tracked = AppLogRecorder.diagnosticCaptureEpoch()
        assertTrue(tracked != untracked)
        assertFalse(AppLogRecorder.operationCaptureCurrent(untracked))
        AppLogRecorder.recordCapturedOrMirror(tracked, "Network", "captured-only", records::add)
        assertTrue(records.isEmpty())
        AppLogRecorder.setEnabled(false)
        AppLogRecorder.recordCapturedOrMirror(tracked, "Network", "late-captured-work", records::add)
        assertTrue(records.isEmpty())
        AppLogRecorder.recordCapturedOrMirror(AppLogRecorder.diagnosticCaptureEpoch(), "Network", "new-untracked-work", records::add)
        assertEquals(listOf("new-untracked-work"), records)
    }

    @Test fun privacyTransitionCannotOvertakeAMirrorAlreadyAdmittedByTheRecorder() {
        val worker = Executors.newFixedThreadPool(2)
        val admitted = CountDownLatch(1)
        val finishMirror = CountDownLatch(1)
        val transitionStarted = CountDownLatch(1)
        val transitionComplete = CountDownLatch(1)
        val epoch = AppLogRecorder.diagnosticCaptureEpoch()
        try {
            val publication = worker.submit {
                AppLogRecorder.recordCapturedOrMirror(epoch, "Network", "owned-observation") {
                    admitted.countDown()
                    check(finishMirror.await(3, TimeUnit.SECONDS))
                    assertFalse(AppLogRecorder.privateSessionActive)
                }
            }
            assertTrue(admitted.await(3, TimeUnit.SECONDS))
            val transition = worker.submit {
                transitionStarted.countDown()
                AppLogRecorder.setPrivateSession(owner, true)
                transitionComplete.countDown()
            }
            assertTrue(transitionStarted.await(3, TimeUnit.SECONDS))
            assertFalse(transitionComplete.await(100, TimeUnit.MILLISECONDS))
            finishMirror.countDown()
            publication.get(3, TimeUnit.SECONDS)
            transition.get(3, TimeUnit.SECONDS)
            assertTrue(AppLogRecorder.privateSessionActive)
        } finally {
            finishMirror.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
    }
}
