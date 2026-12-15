package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportBatchSubmissionTest {
    @Test fun olderReceiverKeepsOneSavedBatchAndNeverFallsBackToIndividualPosts() {
        val report = IssueReportBatch.snapshot(
            List(12) {
                IssueReport(UUID.randomUUID().toString(), "debug", "1.0", 1, "abcdef0", "16", 36, "Fixture", feature = "chat", errorCode = "NETWORK_TIMEOUT")
            },
            1_800_000_000_000
        ).report
        val approved = report.approvedPayload()
        var supportsBatch = false
        var posts = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.method == "GET") {
                assertEquals("incident-batch", request.url.queryParameter("capabilities"))
                "{\"service\":\"gpt-mobile-issue-reporter\",\"version\":2,\"reportContextVersions\":[1],\"reportDiagnosticFeatures\":" +
                    (if (supportsBatch) "[\"ISSUE_REPORT_BATCH_V1\"]" else "[]") + "}"
            } else {
                posts++
                "{\"reportId\":\"${report.reportId}\",\"number\":42}"
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val submission = IssueReportSubmission("https://reports.example.org", client)
        val blocked = submission.send(report.reportId, approved) as IssueReportSubmission.Failure
        assertEquals("REPORT_SERVICE_UPDATE_REQUIRED", blocked.code)
        assertFalse(blocked.automaticRetry)
        assertEquals(0, posts)
        supportsBatch = true
        assertEquals(IssueReportSubmission.Confirmed(42), submission.send(report.reportId, approved))
        assertEquals(1, posts)
        assertEquals(approved, report.approvedPayload())
        val rendered = IssueReportGitHubSubmission.render(report, approved)
        assertTrue(rendered.toString().contains("12 incidents"))
        assertTrue(rendered.toString().contains(report.reportId))
    }
}
