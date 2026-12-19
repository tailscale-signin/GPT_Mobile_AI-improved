package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.SavedEvidenceAccessDenied
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubStatusReceiptCompletionTest {
    @Test fun verifiedStatusPublishesWithUnusedOrUnspecifiedCallAllowanceAndNoModelRound() = runBlocking {
        for (allowance in listOf(24, null)) {
            val fixture = fixture()
            var report: JsonObject? = null
            val events = requireNotNull(session(fixture, allowance, publication = { report = it }).completeFromReceipts(emptyList())).toList()

            assertEquals(ProviderEvent.Completed, events.last())
            assertEquals(JsonPrimitive(true), report?.get("completion_verified"))
            assertEquals(JsonPrimitive("COMPLETED"), report?.get("task_outcome"))
            assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains("Repository status"))
            assertFalse(events.any { it is ProviderEvent.ToolCall || it is ProviderEvent.Failed })
        }
    }

    @Test fun missingChecksRemainCollectableWhileCallAllowanceRemains() = runBlocking {
        val fixture = fixture(includeChecks = false)
        var publications = 0
        assertNull(session(fixture, 24, publication = { publications++ }).completeFromReceipts(emptyList()))
        assertEquals(0, publications)
        val (receipts, epoch) = fixture.book.snapshot()
        assertEquals(JsonPrimitive("checks"), GitHubStatusRequest.nextCall(fixture.tools, receipts, NOW, epoch)?.arguments?.get("action"))
    }

    @Test fun completeOrdinaryStatusDoesNotFinishTheAcceptedSevenCriterionHealthTask() = runBlocking {
        val task = GitHubQuickWorkflow.defaults.single { it.id == "status" }.prompt
        val fixture = fixture(task = task)
        assertEquals(7, GitHubStatusRequest.requirements(task).size)
        assertNull(session(fixture, 24, task = task).completeFromReceipts(emptyList()))
        val (receipts, epoch) = fixture.book.snapshot()
        assertEquals(JsonPrimitive("branch"), GitHubStatusRequest.nextCall(fixture.tools, receipts, NOW, epoch, task)?.arguments?.get("action"))
    }

    @Test fun savedAcknowledgementsAndReportsDoNotReplaceMissingNativeStatusProof() = runBlocking {
        for (claim in listOf(false, true)) {
            val fixture = fixture(includeChecks = false)
            val (receipts, epoch) = fixture.book.snapshot()
            val savedReport = buildJsonObject {
                put("completion_verified", claim)
                put("task_outcome", if (claim) "COMPLETED" else "PARTIAL")
            }
            assertTrue(fixture.book.retainAnswerIfCurrent("Acknowledged. Saved application report and progress.", savedReport, epoch, receipts.keys))
            val retained = requireNotNull(fixture.book.retainedAnswer())
            assertEquals("Acknowledged. Saved application report and progress.", retained.first)
            assertEquals(savedReport, retained.second)
            assertNull(session(fixture, 24).completeFromReceipts(emptyList()))
        }
    }

    @Test fun exhaustedIncompleteStatusPublishesPartialEvidenceWithoutClaimingCompletion() = runBlocking {
        val fixture = fixture(includeChecks = false)
        var report: JsonObject? = null
        val events = requireNotNull(session(fixture, 0, publication = { report = it }).completeFromReceipts(emptyList())).toList()

        assertEquals(JsonPrimitive(false), report?.get("completion_verified"))
        assertTrue(events.last() is ProviderEvent.Failed)
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
    }

    @Test fun expiredEvidenceAtTheCallLimitRetainsAStatusCheckpointWithoutExtraction() = runBlocking {
        val fixture = fixture()
        var report: JsonObject? = null
        val stopped = session(fixture, 0, clock = { NOW + GitHubEvidencePolicy.MAX_AGE_MS + 1 }, publication = { report = it })
        val events = requireNotNull(stopped.completeFromReceipts(emptyList())).toList()
        val retained = requireNotNull(report)
        assertEquals(JsonPrimitive(false), retained["completion_verified"])
        assertTrue("status_checkpoint" in retained)
        assertFalse(retained.toString().contains("GITHUB_EXTRACTION_UNAVAILABLE"))
        assertFalse(events.any { it is ProviderEvent.Completed || it is ProviderEvent.ToolCall })
        assertTrue(events.last() is ProviderEvent.Failed)
    }

    @Test fun staleStatusDoesNotFinishWithUnusedCallAllowance() = runBlocking {
        val fixture = fixture()
        assertNull(session(fixture, 24, clock = { NOW + GitHubEvidencePolicy.MAX_AGE_MS + 1 }).completeFromReceipts(emptyList()))
    }

    @Test fun unknownWriteOutcomeBlocksReceiptCompletionEvenWhenStatusFactsAreComplete() = runBlocking {
        val fixture = fixture()
        fixture.book.observe(
            ProviderEvent.ToolCall("uncertain-write", "github_write", buildJsonObject { put("action", "commit") }),
            AgentToolResult("uncertain-write", ToolResultContent.Text("Response lost"), true, errorCode = "TIMEOUT_OUTCOME_UNKNOWN", dispatched = true)
        )
        assertNull(session(fixture, 24).completeFromReceipts(emptyList()))
    }

    @Test fun authorityRevocationAndCancellationCannotTurnAReadyStatusIntoSuccess() = runBlocking {
        for (rejection in listOf(SavedEvidenceAccessDenied(), CancellationException("User stopped the run"))) {
            val fixture = fixture()
            var published = false
            val ready = requireNotNull(session(fixture, 24, validate = { throw rejection }, publication = { published = true }).completeFromReceipts(emptyList()))
            var caught: Exception? = null
            try {
                ready.toList()
            } catch (error: Exception) {
                caught = error
            }
            assertSame(rejection, caught)
            assertFalse(published)
        }
    }

    private data class Fixture(val book: GitHubEvidenceBook, val tools: List<AgentToolDefinition>)

    private suspend fun fixture(includeChecks: Boolean = true, task: String = "status"): Fixture {
        val tools = listOf("github_context", "github_pr", "github_ci", "github_write").map { GitHubOperationTool.definition(it) }
        val rows = mutableMapOf<String, JsonObject>()
        val book = GitHubEvidenceBook("status-completion", "owner/repo", "main", tools.mapTo(mutableSetOf()) { it.name }, now = { NOW }, load = { rows[it] }, save = { id, row -> rows[id] = row }, runtimeIdentity = { buildJsonObject {} })
        book.retainTaskContract(task, 1, tools, 32, acceptedHeadSha = HEAD)
        val sources = listOf(
            Triple("github_context", "status", """{"repository":{"full_name":"owner/repo"},"branch":"main","commit_sha":"$HEAD","latest_workflow":{"head_sha":"$HEAD","head_branch":"main","status":"completed","conclusion":"success"}}"""),
            Triple("github_context", "checks", """{"commit_sha":"$HEAD","checks":0,"statuses":0,"check_details":{"total_count":0,"check_runs":[]},"status_details":{"total_count":0,"statuses":[]}}"""),
            Triple("github_pr", "list", """{"pull_requests":[],"has_more":false}"""),
            Triple("github_context", "commits", """{"commit_sha":"$HEAD","items":[{"sha":"$HEAD"}]}""")
        )
        for ((tool, action, body) in sources.filter { includeChecks || it.second != "checks" }) {
            book.observe(
                ProviderEvent.ToolCall(
                    action,
                    tool,
                    buildJsonObject {
                        put("action", action)
                        if (action == "list") put("state", "open")
                        if (action in setOf("checks", "commits")) put("commit_sha", HEAD)
                    }
                ),
                AgentToolResult(action, ToolResultContent.Json(JsonObject(mapOf("data" to Json.parseToJsonElement(body)))), false)
            )
        }
        return Fixture(book, tools)
    }

    private fun session(
        fixture: Fixture,
        allowance: Int?,
        clock: () -> Long = { NOW },
        validate: suspend () -> Unit = {},
        publication: suspend (JsonObject) -> Unit = {},
        task: String = "status"
    ) = GitHubVerifiedSession(
        object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Receipt completion must not invoke a model")
        },
        fixture.book,
        task,
        { 8192 },
        { error("Native status proof must not invoke a claim extractor") },
        validate,
        {},
        now = clock,
        authorizedTools = fixture.tools,
        remainingToolCalls = { allowance },
        executionCallLimit = 32,
        onPublication = publication
    )

    private companion object {
        const val NOW = 1_000_000L
        val HEAD = "a".repeat(40)
    }
}
