package dev.chungjungsoo.gptmobile.data.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.agent.tool.readUrlFailureReceipt
import dev.chungjungsoo.gptmobile.data.github.GitHubApiContractFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubPrReadStage
import dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetKind
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchStatusReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the packaged recovery code on both emulator images without a network account. */
@RunWith(AndroidJUnit4::class)
class IssueRecoveryInstrumentedTest {
    private fun parsed(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun catalogAndPullRequestChecksStayBoundToTheRequest() {
        val lookup = parsed("""{"action":"describe","names":["github_pr","github_ci"]}""")
        val verbs = setOf("describe")
        val catalog = GitHubRoundPolicy.localInspection(lookup, verbs) { _, _ -> true }
        assertEquals(lookup["names"], catalog?.get("names"))
        assertEquals(JsonPrimitive(true), catalog?.get("catalog_only"))
        assertNull(GitHubRoundPolicy.localInspection(lookup, verbs) { name, _ -> name == "github_pr" })
        val document = buildJsonObject {
            put("number", 4296)
            put("head", buildJsonObject { put("sha", "a".repeat(40)) })
            put("base", buildJsonObject { put("sha", "b".repeat(40)) })
        }
        assertEquals(document, GitHubPrReadStage.metadata(document, 4296))
        val mismatch = runCatching { GitHubPrReadStage.metadata(document, 4295) }.exceptionOrNull()
        assertTrue(mismatch is GitHubApiContractFailure)
    }

    @Test fun pendingChecksRemainUnverifiedAtTheDeadline() {
        val checkpoint = parsed(
            """{"acceptance_ledger":{"requirements":[{"id":"review","criterion":"","required":true,
            "state":"BLOCKED","criterion_contract":{"evidence_producer":"REQUEST_SPECIFIC"},
            "acceptance_mismatch":"SUBORDINATE_PROOF_REQUIRED",
            "proof_obligations":[{"acceptance_state":"NOT_TESTED","evidence_producer":"VALIDATION_JOBS"}]}]}}"""
        )
        val decision = GitHubNextActionPolicy.decide(checkpoint) { name, action -> name == "github_ci" && action == "runs" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
        assertTrue(GitHubIntegrationFinalization.inAnswerWindow(60_000, 54_000))
        val timeout = GitHubIntegrationFinalization.runTimeout(60_000)
        assertEquals("PARTIAL", timeout.taskOutcome)
        assertEquals(JsonPrimitive(false), timeout.failureDetails?.get("request_replay_allowed"))
    }

    @Test fun restoredIncompleteTaskRequestsOnlyTheMissingCheck() {
        val saved = parsed(
            """{"acceptance_ledger":{"requirements":[
                {"id":"source","required":true,"state":"PASS"},
                {"id":"checks","required":true,"state":"BLOCKED","blocker_code":"REQUIRED_OPERATION_BLOCKED",
                 "acceptance_evaluator_branch":"INFORMATIONAL_CLAIMS","acceptance_mismatch":"NO_MATCHING_CLAIMS",
                 "eligible_receipt_count":0,"criterion_contract":{"evidence_producer":"VALIDATION_JOBS"}},
                {"id":"summary","required":true,"state":"NOT_TESTED","pending_dependencies":["checks"]},
                {"id":"publish","required":true,"state":"BLOCKED","waiting_for_approval":true}
            ]}}"""
        )
        val report = parsed(saved.toString())
        val decision = GitHubNextActionPolicy.decide(report) { name, action -> name == "github_ci" && action == "runs" }
        assertEquals(GitHubNextActionPolicy.Action.ACQUIRE, decision.action)
        assertEquals("checks", decision.focus?.criterion)
        assertEquals(mapOf("github_ci" to "runs"), decision.focus?.actions)
        assertEquals(2, decision.deferredCount)
        assertNull(GitHubNextActionPolicy.decide(report) { _, action -> action == "rerun" }.focus)
        assertEquals(saved, report)
    }

    @Test fun issuePagesSurviveSerializationWithoutCrossingScopes() {
        var now = 1L
        val name = "github_issue"
        val request = parsed("""{"action":"context","owner":"owner","repo":"repo","issue_number":4328}""")
        val source = AgentToolResult("original", ToolResultContent.Json(JsonPrimitive("issue report ".repeat(900))), false)
        val views = GitHubResultViews(now = { now }, pageBytes = 2048)
        val first = views.present("scope", name, name, source, request)
        val envelope = (first.content as ToolResultContent.Json).value.jsonObject
        val cursor = envelope.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val saved = requireNotNull(views.checkpoint("scope", first)).second
        val restored = GitHubResultViews(now = { now }, pageBytes = 2048)
        assertTrue(restored.restore("scope", name, name, cursor, parsed(saved.toString())))
        assertTrue(restored.read("foreign", name, name, cursor, "wrong").isError)
        val page = restored.read("scope", name, name, cursor, "next")
        assertFalse(page.isError)
        assertEquals(JsonPrimitive("original"), page.executionReceipt?.get("saved_view_source_call_id"))
        now += 600_000
        val expired = restored.read("scope", name, name, cursor, "expired")
        assertEquals("SAVED_VIEW_UNAVAILABLE", expired.errorCode)
        assertFalse(expired.dispatched)
    }

    @Test fun retainedReadNeverClearsUncertainWrites() {
        val failure = ToolResultEnvelope.error("read", "TIMEOUT_OUTCOME_UNKNOWN", "timeout", dispatched = true)
        val observed = ObservedExecutionOutcome.attach(failure, ToolOperationEffect.READ_ONLY)
        val restored = observed.copy(errorCode = "RECONCILIATION_REQUIRED", executionReceipt = parsed(requireNotNull(observed.executionReceipt).toString()))
        val bound = ToolFailureMetadata.receipt(restored, "read_url", replaySafe = true)
        assertEquals("FAILED", ToolResultEnvelope.executionState(bound))
        assertFalse(ToolReconciliationEvidence.requiresRetainedReconciliation(bound))
        assertTrue(ToolReconciliationEvidence.requiresRetainedReconciliation(ObservedExecutionOutcome.attach(failure, ToolOperationEffect.MUTATION)))
        val wrongCall = restored.copy(executionReceipt = JsonObject(restored.executionReceipt.orEmpty() + ("call_id" to JsonPrimitive("another"))))
        assertTrue(ToolReconciliationEvidence.requiresRestoredReconciliation(wrongCall, replayableRead = true))
    }

    @Test fun quotaAndPaidPagesCannotSilentlyReplayOrInventFindings() {
        for (status in listOf(200, 429)) {
            val quota = ProviderFailure.fromValues(status, null, null, "insufficient_quota")
            assertEquals(ProviderBudgetKind.PROVIDER_QUOTA, quota.budget?.kind)
            assertFalse(quota.retryable)
            assertFalse(quota.blockedMessage().contains("HTTP 200"))
        }
        val page = readUrlFailureReceipt("page", true, true, "SOURCE_PAYMENT_REQUIRED", 402)
        assertEquals(JsonPrimitive(false), page["request_replay_allowed"])
        assertEquals(JsonPrimitive(false), page["retryable"])
        val empty = ResearchStatusReport.render(null, "NO_READABLE_SOURCES")
        assertTrue(empty.contains("No verified conclusion"))
        assertTrue(empty.contains("authorized source"))
    }
}
