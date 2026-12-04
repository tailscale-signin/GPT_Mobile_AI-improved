package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubInteractionAuditTest {
    private fun json(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    @Test fun auditPromptSelectsPrReviewAndExplicitConformanceSelectsCatalog() {
        val audit = "Do a very deep analysis Of this current interaction with GitHub and see what can be improved, especially compared to the repo's latest PR branch. maximum stability and smartness"
        assertTrue(GitHubRequestCompletion.interactionReview(audit))
        assertTrue(GitHubReviewComparison.latestPullRequested(audit))
        assertFalse(GitHubTestChecklist.integration(audit))
        assertTrue(GitHubTestChecklist.integration("Test all GitHub tools and integrations for full conformance."))
    }

    @Test fun preflightUsesTheSameClockAcrossExpiredGrantsAndPendingChoices() {
        val contract = json("""{"schema":"github.task-contract.v1","binding":"abc","repository":"o/r","source_message_id":1,"accepted_at_ms":1000,"deadline_at_ms":61000,"deadline_source":"EXPLICIT_USER_REQUEST","requested_actions":"analyze the current interaction"}""")
        val grant = json("""{"schema":"github.deadline-grant.v1","binding":"abc","repository":"o/r","source_message_id":1,"grant_message_id":2,"accepted_at_ms":62000,"previous_deadline_at_ms":61000,"deadline_at_ms":122000,"authorization_source":"EXPLICIT_USER_MESSAGE","authorized_duration_ms":60000,"deadline_source":"EXPLICIT_USER_CONTINUATION"}""")
        assertTrue(GitHubExecutionLimits.validDeadlineGrant(grant, contract, 63000))
        assertFalse(GitHubExecutionLimits.validDeadlineGrant(grant, JsonObject(contract + ("binding" to JsonPrimitive("other"))), 63000))
        assertEquals("WINDOW_EXPIRED", GitHubExecutionLimits.withDecisionWaits(contract, null, 63000, true).observation)
        assertEquals("WINDOW_OPEN", GitHubExecutionLimits.withDecisionWaits(contract, grant, 63000, true).observation)
        val waiting = JsonObject(contract + ("decision_waits" to json("""{"choice":{"offered_at_ms":2000}}""")))
        assertEquals("WINDOW_OPEN", GitHubExecutionLimits.withDecisionWaits(waiting, null, 63000, true).observation)
    }

    @Test fun compactIncidentJoinsOnlyItsRunAndOmitsFreeformContent() {
        val rows = listOf(
            json("""{"source_run_id":"r","trusted":true,"success":true,"receipt_id":"first"}"""),
            json("""{"source_run_id":"r","success":false,"tool":"github_pr","call_id":"call","receipt_id":"last","arguments":{"action":"context","body":"private input"},"error_code":"APP_ERROR","execution":{"pr_read_stage":"FILES","http_status":200,"observed_pr_head_sha":"${"a".repeat(40)}"}}"""),
            json("""{"source_run_id":"other","success":false,"error_code":"WRONG_RUN"}""")
        )
        val summary = GitHubRunIncident.project("r", 100, rows, json("""{"task_outcome":"PARTIAL"}"""))
        assertEquals(JsonPrimitive("FILES"), summary["pr_read_stage"])
        assertEquals(JsonPrimitive(200), summary["http_status"])
        assertNotNull(summary["last_successful_receipt_sha256"])
        assertFalse("private input" in summary.toString())
        assertFalse("WRONG_RUN" in summary.toString())
    }
}
