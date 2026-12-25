package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A repository status that needs ten check pages takes longer than one reading stays current. */
class GitHubCollectionWindowTest {
    private var clock = 1_000_000L
    private var head = "a".repeat(40)
    private val tools = listOf("github_context", "github_pr", "github_ci").map { GitHubOperationTool.definition(it) }

    @Test fun nineHundredChecksFinishInOnePassEvenWhenEveryReadIsSlow() = runBlocking {
        val collected = collect(run = "run-1", secondsPerRead = 14)
        assertEquals((1..10).toList(), collected.checkPages)
        assertEquals("One look at the branch opens the collection and one confirms it", 2, collected.statusReads)
        assertEquals(JsonPrimitive(true), collected.report["completion_verified"])
        assertEquals(JsonPrimitive("COMPLETED"), collected.report["task_outcome"])
        assertTrue(collected.calls <= 20)
        assertTrue(collected.text, Regex("Collected from 1970-01-01T00:1\\d:\\d\\dZ to 1970-01-01T00:\\d\\d:\\d\\dZ").containsMatchIn(collected.text))
    }

    @Test fun aQuickCollectionNeedsNoConfirmationAndStatesNoPeriod() = runBlocking {
        val collected = collect(run = "run-1", secondsPerRead = 2)
        assertEquals(1, collected.statusReads)
        assertEquals(JsonPrimitive(true), collected.report["completion_verified"])
        assertFalse(collected.text.contains("Collected from"))
    }

    @Test fun aBranchThatMovedMeanwhileIsReadAgainInsteadOfMixingTwoCommits() = runBlocking {
        val collected = collect(run = "run-1", secondsPerRead = 18, moveHeadAfter = 7, totalChecks = 350)
        assertEquals(JsonPrimitive(true), collected.report["completion_verified"])
        assertEquals(listOf(1, 2, 3, 4, 1, 2, 3, 4), collected.checkPages)
        assertTrue(collected.text.contains("b".repeat(40)))
        assertFalse(collected.text.contains("a".repeat(40)))
    }

    @Test fun readingsFromAnEarlierRunStillExpireAfterTwoMinutes() {
        val receipt = receipt("run-1")
        val rows = mapOf("r" to receipt)
        val later = clock + GitHubEvidencePolicy.MAX_AGE_MS + 1
        assertSame(rows, GitHubCollectionWindow.hold(rows, "run-2", 0, later))
        assertSame(rows, GitHubCollectionWindow.hold(rows, null, 0, later))
        assertSame(rows, GitHubCollectionWindow.hold(rows, "run-1", 1, later))
        assertSame("A recent reading needs no lease", rows, GitHubCollectionWindow.hold(rows, "run-1", 0, clock + 1000))
        assertFalse(GitHubStatusEvidence.fresh(receipt, later, 0))
        val held = GitHubCollectionWindow.hold(rows, "run-1", 0, later).getValue("r")
        assertTrue(GitHubStatusEvidence.fresh(held, later, 0))
        assertEquals("The saved observation time never moves", receipt["observed_at_ms"], held["observed_at_ms"])
        // A copied lease lapses like the reading it was made from.
        assertFalse(GitHubStatusEvidence.fresh(held, later + GitHubEvidencePolicy.MAX_AGE_MS + 1, 0))
    }

    @Test fun cachedFailedAndVeryOldReadingsNeverReceiveALease() {
        val later = clock + GitHubEvidencePolicy.MAX_AGE_MS + 1
        for (changed in listOf(
            JsonObject(receipt("run-1") + ("evidence_origin" to JsonPrimitive("CACHED"))),
            JsonObject(receipt("run-1") + ("success" to JsonPrimitive(false))),
            JsonObject(receipt("run-1") + ("trusted" to JsonPrimitive(false))),
            JsonObject(receipt("run-1") + ("verification_eligible" to JsonPrimitive(false)))
        )) {
            val rows = mapOf("r" to changed)
            assertSame(rows, GitHubCollectionWindow.hold(rows, "run-1", 0, later))
        }
        val rows = mapOf("r" to receipt("run-1"))
        assertSame(rows, GitHubCollectionWindow.hold(rows, "run-1", 0, clock + GitHubCollectionWindow.MAX_MILLIS + 1))
    }

    @Test fun aCollectionWithoutItsRunIdentityKeepsTheOldTwoMinuteRule() = runBlocking {
        val collected = collect(run = null, secondsPerRead = 14)
        assertEquals(JsonPrimitive(false), collected.report["completion_verified"])
        assertTrue("The inventory restarts", collected.checkPages.count { it == 1 } > 1)
    }

    private fun receipt(run: String) = buildJsonObject {
        put("source_run_id", run)
        put("tool", "github_context")
        put("arguments", buildJsonObject { put("action", "status") })
        put("trusted", true)
        put("success", true)
        put("verification_eligible", true)
        put("evidence_origin", "LIVE")
        put("observed_at_ms", clock)
        put("epoch", 0)
    }

    private class Collected(val calls: Int, val checkPages: List<Int>, val statusReads: Int, val report: JsonObject, val text: String)

    private suspend fun collect(run: String?, secondsPerRead: Int, moveHeadAfter: Int? = null, totalChecks: Int = 999): Collected {
        val saved = linkedMapOf<String, JsonObject>()
        val task = GitHubQuickWorkflow.defaults.single { it.id == "status" }.prompt
        val book = GitHubEvidenceBook(
            "collection",
            "owner/repo",
            "main",
            tools.mapTo(mutableSetOf()) { it.name },
            now = { clock },
            load = { saved[it] },
            save = { id, row -> saved[id] = row },
            runtimeIdentity = { JsonObject(emptyMap()) },
            sourceRunId = run
        )
        book.retainTaskContract(task, 1, tools, 32, acceptedHeadSha = head)
        var remaining = 32
        var report = JsonObject(emptyMap())
        val session = GitHubVerifiedSession(
            object : AgentProviderSession {
                override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = error("Status collection must not invoke a model")
            },
            book,
            task,
            { 8192 },
            { error("Native status proof must not invoke a claim extractor") },
            {},
            {},
            now = { clock },
            authorizedTools = tools,
            remainingToolCalls = { remaining },
            executionCallLimit = 32,
            onPublication = { report = it },
            collectionRunId = run
        )
        val pages = mutableListOf<Int>()
        var statusReads = 0
        var calls = 0
        while (true) {
            val events = (session.completeFromReceipts(emptyList()) ?: session.streamRound(tools, emptyList())).toList()
            val call = events.filterIsInstance<ProviderEvent.ToolCall>().singleOrNull()
            if (call == null) {
                val text = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
                return Collected(calls, pages, statusReads, report, text)
            }
            check(remaining-- > 0)
            calls++
            when (call.arguments.action()) {
                "checks" -> pages += (call.arguments["page"] as? JsonPrimitive)?.intOrNull ?: 1
                "status" -> statusReads++
            }
            val body = source(call, totalChecks)
            clock += secondsPerRead * 1000L
            if (calls == moveHeadAfter) head = "b".repeat(40)
            val execution = buildJsonObject {
                put("schema", "github.dispatch.v1")
                put("phase", "OBSERVED")
                put("read_requests", 1)
            }
            book.observe(call, AgentToolResult(call.callId, ToolResultContent.Json(JsonObject(mapOf("data" to body))), false, executionReceipt = execution, dispatched = true))
        }
    }

    private fun JsonObject.action() = (get("action") as JsonPrimitive).contentOrNull

    private fun source(call: ProviderEvent.ToolCall, totalChecks: Int): JsonObject = buildJsonObject {
        when (call.name to call.arguments.action()) {
            "github_context" to "status" -> {
                put("repository", buildJsonObject { put("full_name", "owner/repo") })
                put("branch", "main")
                put("commit_sha", head)
                put("status_availability", buildJsonObject { put("latest_workflow", "No workflow run was returned for the selected ref") })
            }
            "github_context" to "checks" -> {
                val page = (call.arguments["page"] as? JsonPrimitive)?.intOrNull ?: 1
                val first = (page - 1) * 100 + 1
                val pinned = (call.arguments.getValue("commit_sha") as JsonPrimitive).content
                put("commit_sha", pinned)
                put("page", page)
                put("per_page", 100)
                put("checks", totalChecks)
                put("statuses", 0)
                put("has_more", page * 100 < totalChecks)
                put(
                    "check_details",
                    buildJsonObject {
                        put("total_count", totalChecks)
                        put(
                            "check_runs",
                            JsonArray(
                                List((totalChecks - first + 1).coerceIn(0, 100)) { index ->
                                    buildJsonObject {
                                        put("id", first + index)
                                        put("name", "Notification ${first + index}")
                                        put("head_sha", pinned)
                                        put("status", "completed")
                                        put("conclusion", "skipped")
                                    }
                                }
                            )
                        )
                    }
                )
                put(
                    "status_details",
                    buildJsonObject {
                        put("total_count", 0)
                        put("statuses", JsonArray(emptyList()))
                    }
                )
            }
            "github_context" to "commits" -> {
                put("commit_sha", (call.arguments.getValue("commit_sha") as JsonPrimitive).content)
                put("items", JsonArray(listOf(buildJsonObject { put("sha", head) })))
            }
            "github_context" to "branch" -> {
                put(
                    "branch",
                    buildJsonObject {
                        put("name", "main")
                        put("commit", buildJsonObject { put("sha", head) })
                    }
                )
                put(
                    "policy",
                    buildJsonObject {
                        put("required_checks_complete", true)
                        put("required_checks_state", "VERIFIED_NONE")
                    }
                )
            }
            "github_ci" to "runs" -> {
                put("workflow_runs", JsonArray(emptyList()))
                put("returned", 0)
                put("has_more", false)
            }
            "github_pr" to "list" -> {
                put("items", JsonArray(emptyList()))
                put("page", 1)
                put("per_page", 100)
                put("has_more", false)
            }
            else -> error("Unexpected status operation $call")
        }
    }
}
