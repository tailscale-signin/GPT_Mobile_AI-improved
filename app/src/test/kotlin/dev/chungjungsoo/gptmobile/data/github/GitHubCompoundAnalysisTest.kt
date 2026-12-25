package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCompoundAnalysisTest {
    private val request = "Analyze this conversation and compare the latest PR to its base."
    private val audit = "# GitHub session audit\n\nOf the 2 retained runs in this chat, 1 completed."
    private fun captured() = requireNotNull(GitHubCompoundAnalysis.capture("current-run", 7, request, audit, listOf("earlier-1", "earlier-2")))
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test fun compoundIntentUsesTheSharedConversationClassifierWithoutChangingOrdinaryContinuation() {
        assertTrue(GitHubCompoundAnalysis.requested(request))
        assertFalse(GitHubCompoundAnalysis.requested("Continue the latest PR comparison."))
        assertFalse(GitHubCompoundAnalysis.requested("Analyze this conversation."))
        assertFalse(GitHubCompoundAnalysis.requested("Compare the latest PR.\n```text\nAnalyze this conversation\n```"))
    }

    @Test fun blockedComparisonRetainsIndependentNativeObservationsWithoutChangingAcceptance() {
        val verdict = json("""{"task_outcome":"BLOCKED","completion_verified":false,"review_state":{"state":"BASELINE_REQUIRED","comparison_verified":false},"acceptance_ledger":{"completion_verified":false}}""")
        val result = GitHubCompoundAnalysis.compose("The PR comparison needs its baseline.", verdict, captured())
        assertTrue(result.text.contains(audit))
        assertTrue(result.text.contains("The PR comparison needs its baseline."))
        assertTrue(result.text.contains("partial contribution"))
        assertEquals(verdict, JsonObject(result.report - "compound_deliverables"))
        val deliverables = result.report.getValue("compound_deliverables").jsonObject
        assertEquals(JsonPrimitive("BLOCKED"), deliverables.getValue("repository_comparison").jsonObject["state"])
        assertEquals(JsonPrimitive(false), deliverables.getValue("conversation_observations").jsonObject["repository_acceptance_credit"])
        assertEquals(JsonPrimitive(false), deliverables["complete"])
    }

    @Test fun exactRunChatAndRequestPreventContextLeakageToChildrenOrReplacementTasks() {
        val context = GitHubCompoundAnalysisContext(captured())
        assertTrue(context.forTask("current-run", 7, request) != null)
        assertNull(context.forTask("child-run", 7, request))
        assertNull(context.forTask("current-run", 8, request))
        assertNull(context.forTask("current-run", 7, request + " Instead merge it."))
    }

    @Test fun absentHistoryRemainsAnExplicitLimitedDeliverable() {
        val report = requireNotNull(GitHubCompoundAnalysis.capture("current-run", 7, request, "No retained session runs are available.", emptyList()))
        val result = GitHubCompoundAnalysis.compose("Repository scope remains blocked.", json("""{"task_outcome":"BLOCKED"}"""), report)
        val observation = result.report.getValue("compound_deliverables").jsonObject.getValue("conversation_observations").jsonObject
        assertEquals(JsonPrimitive("NO_RETAINED_SESSION_RUNS"), observation["state"])
        assertEquals(JsonPrimitive(false), observation["semantic_analysis_complete"])
        assertFalse(result.text.contains("diagnosis confirmed"))
    }

    @Test fun unavailableHistoryDoesNotBecomeAnEmptyHistoryClaimOrBlockRepositoryPresentation() {
        val report = requireNotNull(
            GitHubCompoundAnalysis.capture(
                "current-run",
                7,
                request,
                "Retained session records could not be read.",
                emptyList(),
                sourceAvailability = GitHubCompoundAnalysis.SourceAvailability.UNAVAILABLE
            )
        )
        val result = GitHubCompoundAnalysis.compose("The comparison is pending its source evidence.", JsonObject(emptyMap()), report)
        val observation = result.report.getValue("compound_deliverables").jsonObject.getValue("conversation_observations").jsonObject
        assertEquals(JsonPrimitive("SOURCE_UNAVAILABLE"), observation["state"])
        assertEquals(JsonPrimitive("UNAVAILABLE"), observation["source_availability"])
        assertTrue(result.text.contains("The comparison is pending its source evidence."))
        assertFalse(result.text.contains("No retained session runs were found"))
        assertEquals(JsonPrimitive(false), observation["semantic_analysis_complete"])
    }

    @Test fun reportOwnsItsSourceListAndRejectsContradictoryAvailability() {
        val sourceIds = mutableListOf("earlier-1")
        val report = requireNotNull(GitHubCompoundAnalysis.capture("current-run", 7, request, audit, sourceIds))
        sourceIds += "current-run"
        assertEquals(listOf("earlier-1"), report.sourceRunIds)
        assertNull(GitHubCompoundAnalysis.capture("current-run", 7, request, audit, emptyList(), GitHubCompoundAnalysis.SourceAvailability.AVAILABLE))
        assertNull(GitHubCompoundAnalysis.capture("current-run", 7, request, audit, listOf("earlier-1"), GitHubCompoundAnalysis.SourceAvailability.EMPTY))
    }

    @Test fun compositionDoesNotDuplicateTheNativeReportOrDiscardAnOversizedExistingAnswer() {
        val native = captured()
        val first = GitHubCompoundAnalysis.compose("Partial repository findings.", json("""{"task_outcome":"PARTIAL"}"""), native)
        val repeated = GitHubCompoundAnalysis.compose(first.text, first.report, native)
        assertEquals(first.text, repeated.text)
        val existing = "x".repeat(1_048_576)
        val bounded = GitHubCompoundAnalysis.compose(existing, JsonObject(emptyMap()), native)
        assertEquals(existing, bounded.text)
        assertEquals(JsonPrimitive("BLOCKED_RESULT_ALLOWANCE"), bounded.report.getValue("compound_deliverables").jsonObject.getValue("conversation_observations").jsonObject["state"])
        val prefixSize = first.text.length - "Partial repository findings.".length
        val almostFull = "x".repeat(1_048_576 - prefixSize)
        val suffixBounded = GitHubCompoundAnalysis.compose(almostFull, JsonObject(emptyMap()), native, reservedSuffixCharacters = 1)
        assertEquals(almostFull, suffixBounded.text)
        assertEquals(JsonPrimitive(false), suffixBounded.report.getValue("compound_deliverables").jsonObject.getValue("conversation_observations").jsonObject["included_in_prepared_answer"])
    }

    @Test fun corruptOrOversizedReportsCannotBecomeNativeDeliverables() {
        assertNull(GitHubCompoundAnalysis.capture("current-run", 7, request, "x".repeat(32 * 1024 + 1), emptyList()))
        assertNull(GitHubCompoundAnalysis.capture("current-run", 7, request, audit, listOf("current-run")))
        val valid = captured()
        val changed = GitHubCompoundAnalysis.Report(valid.runId, valid.chatId, valid.requestSha256, "Changed", valid.sourceRunIds, valid.reportSha256)
        assertNull(GitHubCompoundAnalysisContext(changed).forTask("current-run", 7, request))
        val verdict = json("""{"task_outcome":"BLOCKED"}""")
        assertEquals(GitHubCompoundAnalysis.Composition("Original", verdict), GitHubCompoundAnalysis.compose("Original", verdict, changed))
    }
}
