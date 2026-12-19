package dev.chungjungsoo.gptmobile.data.diagnostics

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class IssueReportCorrelationIndexTest {
    @Test fun crashTypeFramesAndExactProcessExitJoinSurviveRestartWithoutPrivateMessages() = runBlocking {
        val file = File.createTempFile("crash-correlation", ".json").apply { delete() }
        try {
            val failure = IllegalStateException("private request text")
            failure.stackTrace = arrayOf(StackTraceElement("dev.chungjungsoo.gptmobile.Render", "draw", "Private.kt", 31))
            val report = IssueReport.debug(ReportFeature.APP, "JVM_CRASH", emptyList(), failure)
            val causal = JvmCrashCausalEvidence.capture(failure, 42, "a42d2143-4db1-41e7-a480-3e2e7a920dfa", 1000)
            IssueReportCorrelationIndex(file).retain(report, causal)
            val restarted = IssueReportCorrelationIndex(file)
            restarted.retain(report, JvmCrashCausalEvidence.joinExit(causal, 42, "a42d2143-4db1-41e7-a480-3e2e7a920dfa", 1200))
            restarted.retain(report)
            val row = restarted.snapshot().single()
            assertEquals(JsonPrimitive(report.errorType), row["errorType"])
            assertTrue(row["frames"].toString().contains("Render.draw"))
            assertTrue(row["crashEvidence"].toString().contains("EXACT_PID_SESSION_AND_CRASH_WINDOW"))
            assertFalse(file.readText().contains("private request text"))
            assertFalse(file.readText().contains("Private.kt"))
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
        }
    }

    @Test fun recurringSignatureKeepsEachIncidentAndSeparatesBuildsAcrossRestart() = runBlocking {
        val file = File.createTempFile("issue-recurrence", ".json").apply { delete() }
        try {
            val fields = mapOf("diagnostic_area" to "INCIDENT", "incident_recurrence_group_hash" to "a".repeat(64), "incident_episode_basis" to "UNAVAILABLE")
            val first = IssueReport.manual("first incident", "no runtime attribution", emptyList()).copy(
                context = IssueReportContext.fromFields("CODE_ONLY", fields)
            )
            val second = first.copy(reportId = UUID.randomUUID().toString())
            val laterBuild = first.copy(reportId = UUID.randomUUID().toString(), build = first.build + 1)
            val index = IssueReportCorrelationIndex(file)
            listOf(first, second, laterBuild).forEach { index.retain(it) }
            val restarted = IssueReportCorrelationIndex(file)
            restarted.retain(second)
            val rows = restarted.snapshot()
            assertEquals(3, rows.size)
            assertEquals(listOf(first, second, laterBuild).map { JsonPrimitive(it.reportId) }, rows.map { it["reportId"] })
            assertEquals(listOf(2, 2, 1).map(::JsonPrimitive), rows.map { it["retainedOccurrences"] })
            assertTrue(rows.all { it["recurrenceEstablishesDuplicate"] == JsonPrimitive(false) })
            assertTrue(rows.all { it["recurrenceScope"] == JsonPrimitive("SAME_BUILD_SIGNATURE_IN_RETAINED_HISTORY") })
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
        }
    }

    @Test fun initializationDoesNotResolveStorageOnTheApplicationThread() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(application.cacheDir, "correlation-startup-${UUID.randomUUID()}")
        val accesses = AtomicInteger()
        val owner = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File {
                accesses.incrementAndGet()
                assertFalse(Thread.currentThread() === Looper.getMainLooper().thread)
                return directory
            }
        }
        try {
            IssueReportIncidents.initialize(owner)
            assertEquals(0, accesses.get())
            IssueReportIncidents.retainCorrelation(IssueReport.manual("Report", "Description", emptyList()))
            assertEquals(1, accesses.get())
            assertTrue(File(directory, "issue-report-correlations.json").isFile)
        } finally {
            IssueReportIncidents.initialize(application)
            directory.deleteRecursively()
        }
    }

    @Test fun reportUuidAndSafeIncidentContextSurviveRestartAndRepeatedRetentionWithoutLogs() = runBlocking {
        val file = File.createTempFile("issue-correlation", ".json").apply { delete() }
        try {
            val report = IssueReport.manual("private title", "private description", emptyList()).copy(
                context = IssueReportContext.fromFields("CHAT_FAILURE", mapOf("run_id" to "exact-run", "invocation_id" to "exact-invocation", "http_status" to 409))
            )
            IssueReportCorrelationIndex(file).retain(report)
            val restarted = IssueReportCorrelationIndex(file)
            restarted.retain(report)
            val row = restarted.snapshot().single()
            assertEquals(JsonPrimitive(report.reportId), row["reportId"])
            assertEquals(IssueReport.json.encodeToJsonElement(IssueReportContext.serializer(), report.context!!), row["context"])
            val raw = file.readText()
            assertFalse(raw.contains("private title"))
            assertFalse(raw.contains("private description"))
            assertFalse(raw.contains("exact-run"))
            assertFalse(raw.contains("exact-invocation"))
            assertTrue(runCatching { restarted.retain(report.copy(context = IssueReportContext.fromFields("CODE_ONLY"))) }.isFailure)
            assertEquals(row, restarted.snapshot().single())
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
        }
    }

    @Test fun historyIsBoundedAndCorruptionIsExplicitRatherThanAnEmptySuccess() = runBlocking {
        val file = File.createTempFile("issue-correlation", ".json").apply { delete() }
        try {
            val index = IssueReportCorrelationIndex(file)
            val reports = List(65) { IssueReport.debug(ReportFeature.CHAT, "CHAT_FAILED", emptyList()) }
            reports.forEach { index.retain(it) }
            val rows = index.snapshot()
            assertEquals(64, rows.size)
            assertEquals(JsonPrimitive(reports[1].reportId), rows.first()["reportId"])
            assertEquals(JsonPrimitive(reports.last().reportId), rows.last()["reportId"])
            file.writeText("invalid local index")
            assertTrue(runCatching { index.snapshot() }.isFailure)
        } finally {
            file.delete()
            File(file.path + ".bak").delete()
        }
    }
}
