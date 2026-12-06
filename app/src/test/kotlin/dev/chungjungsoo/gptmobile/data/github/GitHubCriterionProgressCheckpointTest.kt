package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskCriterionState
import dev.chungjungsoo.gptmobile.data.diagnostics.TaskProgressObservation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCriterionProgressCheckpointTest {
    @Test fun nativeReadArrivalAdvancesInspectionWithoutAnswerExtraction() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val head = "a".repeat(40)
        val task = "Inspect repository instructions"
        val observations = mutableListOf<TaskProgressObservation>()
        fun current() = saved.entries.firstOrNull { it.key.startsWith("verification_current_") }?.value
        val book = GitHubEvidenceBook(
            "task",
            "owner/repo",
            "main",
            setOf("github_context", "github_read"),
            now = { 10_000L },
            load = { saved[it] },
            save = { id, value -> saved[id] = value },
            authorizationRevision = "policy",
            observeCriterion = { observation ->
                assertEquals(JsonPrimitive(observation.criterionState!!.name), requireNotNull(current()).getValue("requirements").jsonArray.single().jsonObject["acceptance_state"])
                observations += observation
            }
        )
        suspend fun observe(id: String, tool: String, args: JsonObject, result: JsonObject) {
            val call = ProviderEvent.ToolCall(id, tool, args)
            book.observe(call, AgentToolResult(id, ToolResultContent.Json(result), false))
        }
        observe(
            "status",
            "github_context",
            buildJsonObject { put("action", "status") },
            buildJsonObject {
                put("branch", "main")
                put("commit_sha", head)
                put("repository", buildJsonObject { put("default_branch", "main") })
            }
        )
        suspend fun source(id: String, start: Int, end: Int) {
            observe(
                id,
                "github_read",
                buildJsonObject {
                    put("commit_sha", head)
                    put(
                        "ranges",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", "AGENTS.md")
                                    put("start_line", start)
                                    put("end_line", end)
                                }
                            )
                        )
                    )
                },
                buildJsonObject {
                    put("commit_sha", head)
                    put(
                        "items",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("path", "AGENTS.md")
                                    put("sha", "b".repeat(40))
                                    put("expected_blob_sha", "b".repeat(40))
                                    put("commit_sha", head)
                                    put("start_line", start)
                                    put("end_line", end)
                                    put("total_lines", 4)
                                    put("content", (start..end).joinToString("\n") { "Repository instruction $it" })
                                    put("range_complete", true)
                                }
                            )
                        )
                    )
                }
            )
            book.retainProgress(task, emptyList())
        }
        source("first", 1, 2)
        assertTrue(observations.isEmpty())
        assertEquals(JsonPrimitive("NOT_TESTED"), requireNotNull(current()).getValue("requirements").jsonArray.single().jsonObject["acceptance_state"])
        source("last", 3, 4)
        val completeProof = requireNotNull(current())
        val criterion = completeProof.getValue("requirements").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("PASS"), criterion["acceptance_state"])
        assertEquals(JsonPrimitive("INCREMENTAL_NATIVE_PROOF"), criterion["acceptance_evaluator_branch"])
        assertTrue(GitHubCriterionContinuity.KEY in criterion)
        assertEquals(JsonPrimitive(false), completeProof["completion_verified"])
        assertEquals(JsonPrimitive(false), completeProof["response_prepared"])
        assertEquals(JsonPrimitive(false), completeProof["response_delivered"])
        assertEquals(TaskCriterionState.PASS, observations.single().criterionState)
        assertEquals(TaskCriterionState.NOT_TESTED, observations.single().previousCriterionState)
        assertTrue(observations.single().valid())
        book.retainProgress(task, emptyList())
        assertEquals(1, observations.size)
    }

    @Test fun evidenceBookPersistsQualifiedCriteriaAcrossInterruptedProgressAndRestart() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val task = "Explain the selected repository."
        val observations = mutableListOf<TaskProgressObservation>()
        fun current() = saved.entries.firstOrNull { it.key.startsWith("verification_current_") }?.value
        fun book(policy: String = "policy") = GitHubEvidenceBook(
            "task", "owner/repo", "main", setOf("github_context"), now = { 10_000L },
            load = { saved[it] }, save = { id, value -> saved[id] = value },
            retainedIds = { saved.keys.filter { it.startsWith("ev_") } }, latestVerdict = ::current,
            authorizationRevision = policy,
            observeCriterion = observations::add
        )
        val original = book()
        val call = ProviderEvent.ToolCall("status", "github_context", buildJsonObject { put("action", "status") })
        original.observe(
            call,
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("branch", "main")
                        put("commit_sha", "a".repeat(40))
                        put("repository", buildJsonObject { put("default_branch", "main") })
                    }
                ),
                false
            )
        )
        original.retainProgress(task, emptyList())
        val pending = requireNotNull(current())
        val receipts = original.snapshot().first
        val rows = pending.getValue("requirements").jsonArray.map { value ->
            JsonObject(
                value.jsonObject + buildJsonObject {
                    put("status", "PASS")
                    put("acceptance_state", "PASS")
                    put("acceptance", "Native source observation established this criterion")
                    put("receipt_ids", JsonArray(receipts.keys.map(::JsonPrimitive)))
                }
            )
        }
        original.retainVerdict(JsonObject(pending + ("requirements" to JsonArray(rows))))
        assertEquals(rows.size, observations.size)
        assertTrue(observations.all { it.criterionState == TaskCriterionState.PASS })
        assertTrue(requireNotNull(current()).getValue("requirements").jsonArray.all { GitHubCriterionContinuity.KEY in it.jsonObject })
        val restarted = book()
        restarted.restore()
        restarted.retainProgress(task, emptyList(), "GITHUB_EXTRACTION_UNAVAILABLE")
        assertEquals(rows.size, observations.size)
        val preserved = requireNotNull(current())
        assertTrue(preserved.getValue("requirements").jsonArray.all { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
        assertTrue(preserved.getValue("requirements").jsonArray.all { it.jsonObject["evaluation_state"] == JsonPrimitive("NOT_REEVALUATED") })
        assertEquals(JsonPrimitive(false), preserved["completion_verified"])
        assertEquals(JsonPrimitive(rows.size), preserved.getValue("acceptance_ledger").jsonObject.getValue("requirement_counts").jsonObject["required_passed"])
        assertTrue(preserved.getValue("acceptance_ledger").jsonObject.getValue("requirements").jsonArray.all { it.jsonObject["evaluation_state"] == JsonPrimitive("NOT_REEVALUATED") })
        val changedPolicy = book("different policy")
        changedPolicy.restore()
        changedPolicy.retainProgress(task, emptyList(), "GITHUB_EXTRACTION_UNAVAILABLE")
        assertFalse(requireNotNull(current()).getValue("requirements").jsonArray.any { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
        assertTrue(observations.drop(rows.size).all { it.previousCriterionState == TaskCriterionState.PASS && it.criterionState != TaskCriterionState.PASS })
    }

    @Test fun rejectedEpochAndFailedCheckpointCannotEmitProgressWhileSinkFailureCannotChangeCommittedState() = runBlocking {
        val saved = linkedMapOf<String, JsonObject>()
        val observations = mutableListOf<TaskProgressObservation>()
        var failCommit = false
        val task = "Explain the selected repository."
        val book = GitHubEvidenceBook(
            "task", "owner/repo", "main", setOf("github_context"), now = { 10_000L },
            load = { saved[it] },
            save = { id, value ->
                if (failCommit && id.startsWith("verification_current_")) error("Checkpoint unavailable")
                saved[id] = value
            },
            authorizationRevision = "policy",
            observeCriterion = {
                observations += it
                error("Diagnostic sink unavailable")
            }
        )
        val call = ProviderEvent.ToolCall("status", "github_context", buildJsonObject { put("action", "status") })
        book.observe(
            call,
            AgentToolResult(
                call.callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("branch", "main")
                        put("commit_sha", "a".repeat(40))
                        put("repository", buildJsonObject { put("default_branch", "main") })
                    }
                ),
                false
            )
        )
        book.retainProgress(task, emptyList())
        fun current() = saved.entries.single { it.key.startsWith("verification_current_") }.value
        val pending = current()
        val (receipts, epoch) = book.snapshot()
        val rows = pending.getValue("requirements").jsonArray.map { row ->
            JsonObject(
                row.jsonObject + buildJsonObject {
                    put("status", "PASS")
                    put("acceptance_state", "PASS")
                    put("receipt_ids", JsonArray(receipts.keys.map(::JsonPrimitive)))
                }
            )
        }
        val verdict = JsonObject(pending + ("requirements" to JsonArray(rows)))
        assertEquals(null, book.retainVerdictIfCurrent(verdict, epoch + 1, receipts.keys))
        assertTrue(observations.isEmpty())
        failCommit = true
        assertTrue(runCatching { book.retainVerdictIfCurrent(verdict, epoch, receipts.keys) }.isFailure)
        assertEquals(pending, current())
        assertTrue(observations.isEmpty())
        failCommit = false
        assertTrue(book.retainVerdictIfCurrent(verdict, epoch, receipts.keys) != null)
        assertEquals(rows.size, observations.size)
        assertTrue(current().getValue("requirements").jsonArray.all { it.jsonObject["acceptance_state"] == JsonPrimitive("PASS") })
        book.retainVerdictIfCurrent(verdict, epoch, receipts.keys)
        assertEquals(rows.size, observations.size)
    }
}
