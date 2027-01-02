package dev.chungjungsoo.gptmobile.data.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubSavedEvidenceQuery
import dev.chungjungsoo.gptmobile.data.agent.tool.readUrlFailureReceipt
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureOptions
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureStage
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticExportMemory
import dev.chungjungsoo.gptmobile.data.diagnostics.StagedDiagnosticCapture
import dev.chungjungsoo.gptmobile.data.github.GitHubApiContractFailure
import dev.chungjungsoo.gptmobile.data.github.GitHubIssueQueue
import dev.chungjungsoo.gptmobile.data.github.GitHubPrReadStage
import dev.chungjungsoo.gptmobile.data.network.error.ProviderBudgetKind
import dev.chungjungsoo.gptmobile.data.network.error.ProviderFailure
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchStatusReport
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

    @Test fun reportedProjectionAndWorkspaceRefStayOnSelectedPull() {
        val rows = parsed("""{"items":[{"number":4468,"title":"test","state":"open","updated_at":"today"}]}""")
        val query = parsed("""{"path":"/items","select":["number","title","state","updated_at"],"limit":100}""")
        val page = GitHubSavedEvidenceQuery.execute(rows, "a".repeat(64), parsed("{}"), "github_issue", "github_issue", "view:0:8192", query, 8192)
        assertNull(page.errorCode)
        val records = page.body.getValue("query_result").jsonObject.getValue("records") as JsonArray
        assertEquals(JsonPrimitive(4468), records.single().jsonObject.getValue("fields").jsonObject["/number"])
        val contract = parsed(
            """{"repository":"owner/repo","accepted_branch":"main","task_source_binding":{
            "schema":"github.task-source-binding.v1","selector":"LATEST_OPEN_PR","repository":"owner/repo",
            "branch":"fix/selected","tool_connection":"selected","head_sha":"${"a".repeat(40)}","head_observation_receipt_id":"observed"}}"""
        )
        val status = parsed("""{"action":"status","ref":"main","verify_live":true}""")
        assertEquals(JsonPrimitive("fix/selected"), GitHubIssueQueue.statusForTarget("github_context_inspect__selected", status, contract)?.get("ref"))
        assertNull(GitHubIssueQueue.statusForTarget("github_context__other", status, contract))
        assertEquals(JsonPrimitive("main"), status["ref"])
    }

    @Test fun journalRecoversBeforeLaterStagesOnAndroid() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = File(cache, "test-export-${java.util.UUID.randomUUID()}")
        check(directory.mkdir())
        try {
            runBlocking {
                val mib = 1024L * 1024
                var free = 34 * mib
                var releases = 0
                val options = DiagnosticCaptureOptions(
                    reducedMemory = true,
                    cooperativeHeapRecovery = true,
                    minimumHeadroomBytes = 4 * mib,
                    memorySampler = { DiagnosticExportMemory(1, 256 * mib, 256 * mib, 256 * mib - free, free) },
                    releaseOptionalCaches = {
                        releases++
                        free = 40 * mib
                    }
                )
                val journal = DiagnosticCaptureStage("run_journal", "run_journal.jsonl") { sink ->
                    repeat(1200) { index ->
                        if (index == 806) free = 3 * mib
                        sink.record("""{"sequence":$index}""")
                    }
                }
                val tail = DiagnosticCaptureStage("timeline", "timeline.jsonl") { it.record("{}") }
                val result = StagedDiagnosticCapture.capture(directory, "journal", listOf(journal, tail), options)
                assertTrue(result.complete)
                assertEquals(1, releases)
                assertEquals(result.manifest, StagedDiagnosticCapture.verify(result.file))
                ZipFile(result.file).use { zip ->
                    zip.getInputStream(zip.getEntry("run_journal.jsonl")).bufferedReader().use { reader ->
                        repeat(1200) { assertEquals("""{"sequence":$it}""", reader.readLine()) }
                        assertNull(reader.readLine())
                    }
                    assertTrue(zip.getEntry("timeline.jsonl").size > 0)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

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
