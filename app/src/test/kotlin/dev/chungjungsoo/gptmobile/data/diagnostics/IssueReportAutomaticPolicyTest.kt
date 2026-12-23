package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueReportAutomaticPolicyTest {
    private val approved = IssueReportRoute(
        IssueReportRoute.Kind.GITHUB,
        connectionUid = "connection",
        accountId = "42",
        accountLogin = "author"
    )

    @Test fun onlyTheApprovedAvailableDestinationCanReceiveAutomaticReports() {
        assertTrue(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, null, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, emptyList()))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, approved, listOf(approved.copy(accountId = "43"))))
        val invalid = approved.copy(accountId = null)
        assertFalse(IssueReportAutomaticPolicy.allowed(true, false, invalid, listOf(invalid)))
    }

    @Test fun debugAndNonPrivateSessionAreRequired() {
        assertFalse(IssueReportAutomaticPolicy.allowed(false, false, approved, listOf(approved)))
        assertFalse(IssueReportAutomaticPolicy.allowed(true, true, approved, listOf(approved)))
    }

    @Test fun ordinaryExternalOutcomesAreNeverPublishedWithoutAPerson() {
        val external = listOf(
            report("read_url", "NETWORK_TIMEOUT"),
            report("read_url", "SOURCE_ACCESS_BLOCKED"),
            report("read_url", "SOURCE_PAYMENT_REQUIRED"),
            report("web_search", "SOURCE_ACCESS_BLOCKED", "search_failure_observation" to "UPSTREAM_CHALLENGE"),
            report("web_search", "SOURCE_UNAVAILABLE", "search_failure_observation" to "NO_ENGINE_SUCCEEDED"),
            report("github_pr", "GITHUB_TRANSIENT_NETWORK", "github_transport_kind" to "DNS"),
            chatFailure("REPOSITORY_TARGET_UNVERIFIED", "repository_admission")
        )
        external.forEach { assertTrue("${it.context?.operation} ${it.errorCode}", IssueReportAutomaticPolicy.external(it)) }
        assertFalse(IssueReportAutomaticPolicy.publishable(IssueReportBatch.snapshot(external, 1_800_000_000_000)))
        assertFalse(IssueReportAutomaticPolicy.publishable(IssueReportBatch.snapshot(external.take(1), 1_800_000_000_000)))
    }

    @Test fun failuresOfTheAppItselfAreStillPublished() {
        val own = listOf(
            report("web_search", "PARSING_ERROR", "search_failure_observation" to "NO_ENGINE_SUCCEEDED"),
            report("web_search", "SOURCE_UNAVAILABLE"),
            report("read_url", "READER_FAILED"),
            report("github_pr", "GITHUB_TRANSIENT_NETWORK", "github_transport_kind" to "TIMEOUT"),
            report("github_context", "GITHUB_LIVE_OBSERVATION_REQUIRED"),
            report("read_url", "NETWORK_TIMEOUT", "requires_reconciliation" to true),
            report("read_url", "NETWORK_TIMEOUT").copy(context = null),
            chatFailure("GITHUB_TOOL_CONTEXT_BUDGET", "provider_admission"),
            chatFailure("REPOSITORY_TARGET_UNVERIFIED", "repository_admission", dispatched = true)
        )
        own.forEach { assertFalse("${it.context?.operation} ${it.errorCode}", IssueReportAutomaticPolicy.external(it)) }
        val mixed = IssueReportBatch.snapshot(listOf(report("read_url", "NETWORK_TIMEOUT"), own.first()), 1_800_000_000_000)
        assertTrue(IssueReportAutomaticPolicy.publishable(mixed))
        assertEquals("A mixed batch keeps every incident", 2, mixed.originals.size)
    }

    private fun chatFailure(code: String, stage: String, dispatched: Boolean = false) = report("chat", code).copy(
        feature = "chat",
        context = IssueReportContext.fromFields(
            "CHAT_FAILURE",
            mapOf("failed_stage" to stage, "dispatched" to dispatched, "remote_acceptance" to if (dispatched) "YES" else "NO", "retryable" to false),
            1_800_000_000_000
        )
    )

    private fun report(operation: String, code: String, vararg fields: Pair<String, Any?>) = IssueReport(
        UUID.randomUUID().toString(), "debug", "0.9.66.19", 153, "42aec14", "16", 36, "Fixture",
        feature = "tools",
        errorCode = code,
        context = IssueReportContext.fromFields(
            "TOOL_RESULT",
            IssueReportIncidentCapsule.fields(
                ReportFeature.TOOLS,
                "TOOL_RESULT",
                code,
                mapOf("run_id" to "run", "call_id" to "call", "tool" to operation, "dispatched" to true, "requires_reconciliation" to false, "failed_stage" to "tool_execution") + fields
            ),
            1_800_000_000_000
        )
    )
}
