package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedEvidencePipelineTest {
    private val name = "github_ci__selected"
    private val head = "a".repeat(40)
    private val tool = GitHubOperationTool.definition("github_ci", name)

    private fun args(action: String) = buildJsonObject {
        put("action", action)
        put("owner", "o")
        put("repo", "r")
        put("run_id", 17)
        put("run_attempt", 1)
        if (action in setOf("logs", "failure", "job")) put("job_id", 29)
        put("expected_head_sha", head)
    }

    private fun log() = buildJsonObject {
        put("head_sha", head)
        put("run_id", 17)
        put("run_attempt", 1)
        put("job_id", 29)
        put("job_status", "completed")
        put("log_complete", true)
        put("truncated", false)
        put("has_more", false)
        put("total_lines", 40)
        put(
            "excerpts",
            JsonArray(
                (1..40).map { line ->
                    buildJsonObject {
                        put("line", line)
                        put("start_offset", 0)
                        put("text", "Failure evidence $line " + "x".repeat(120))
                    }
                }
            )
        )
    }

    private fun page(views: GitHubResultViews, previous: AgentToolResult, id: String, next: Boolean = false): AgentToolExchange {
        val body = (previous.content as ToolResultContent.Json).value.jsonObject
        val recipe = body.getValue(if (next) "continuation_call" else "recovery_call").jsonObject
        val cursor = recipe.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val call = ProviderEvent.ToolCall(id, name, buildJsonObject { put("view_cursor", cursor) })
        return AgentToolExchange(listOf(call), listOf(views.read("scope", "github_ci", name, cursor, id)))
    }

    @Test fun nativeSavedLogPagesHaveAStableTypedBindingAndShareLiveCoverage() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val sourceCall = ProviderEvent.ToolCall("original", name, args("logs"))
        val original = AgentToolResult(sourceCall.callId, ToolResultContent.Json(log()), false)
        val shown = views.present("scope", "github_ci", name, original, sourceCall.arguments)
        val live = GitHubCiReadProgress("Diagnose CI failures")
        assertEquals(true, live.observe(sourceCall, original))
        val fromPages = GitHubCiReadProgress("Diagnose CI failures")
        var current = page(views, shown, "saved-result-consume-first")
        var newLogCoverage = false
        var count = 0
        do {
            val call = current.calls.single()
            val result = current.results.single()
            val bound = requireNotNull(GitHubSavedEvidence.page(call, result))
            assertEquals(GitHubSavedEvidence.Kind.CI_LOG, bound.kind)
            assertEquals(JsonPrimitive(29), bound.arguments["job_id"])
            assertEquals(false, live.observe(call, result))
            if (fromPages.observe(call, result) == true) newLogCoverage = true
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            if (body["continuation_call"] == null) break
            current = page(views, result, "saved-result-consume-${++count}", next = true)
        } while (count < 32)
        assertTrue("Saved log ranges must count as real acquired evidence", newLogCoverage)
        assertTrue(count in 1..31)
    }

    @Test fun fourZeroGainNativeRecoveryRoundsTriggerAChangedPlanAndKeepRestoredCoverage() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val sourceCall = ProviderEvent.ToolCall("original", name, args("logs"))
        val original = AgentToolResult(sourceCall.callId, ToolResultContent.Json(log()), false)
        val shown = views.present("scope", "github_ci", name, original, sourceCall.arguments)
        val sourceExchange = AgentToolExchange(listOf(sourceCall), listOf(original))
        val repeats = (1..4).map { page(views, shown, "saved-result-consume-$it") }
        val progress = GitHubInvestigationProgress("Diagnose CI failures")
        assertNull(progress.observe(sourceExchange))
        repeats.take(3).forEach { assertNull(progress.observe(it)) }
        assertTrue(requireNotNull(progress.observe(repeats.last())).startsWith("Four recovery rounds"))
        val restored = GitHubInvestigationProgress("Diagnose CI failures")
        restored.restore(listOf(sourceExchange) + repeats.take(3))
        assertTrue(requireNotNull(restored.observe(repeats.last())).startsWith("Four recovery rounds"))
    }

    @Test fun advancingNativeLogDeliverySurvivesAlreadyObservedLinesButReplayStillStalls() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val call = ProviderEvent.ToolCall("original", name, args("logs"))
        val original = AgentToolResult(call.callId, ToolResultContent.Json(log()), false)
        val shown = views.present("scope", "github_ci", name, original, call.arguments)
        val originalExchange = AgentToolExchange(listOf(call), listOf(original))
        val pages = mutableListOf(page(views, shown, "provider-call"))
        repeat(4) { index -> pages += page(views, pages.last().results.single(), "saved-result-consume-${index + 1}", next = true) }
        assertTrue(pages.all { it.results.single().sharedResult && !it.results.single().dispatched })
        val progress = GitHubInvestigationProgress("Diagnose CI failures")
        assertNull(progress.observe(originalExchange))
        pages.forEach { assertNull(progress.observe(it)) }
        val restored = GitHubInvestigationProgress("Diagnose CI failures")
        restored.restore(listOf(originalExchange) + pages.take(4))
        assertNull(restored.observe(pages.last()))
        assertNotNull(restored.observe(pages.last()))
        assertNotNull(progress.observe(pages.first()))
        val gap = GitHubInvestigationProgress("Diagnose CI failures")
        assertNull(gap.observe(originalExchange))
        repeat(3) { assertNull(gap.observe(pages.first())) }
        assertNotNull("Skipping a fragment must not advance the reader", gap.observe(pages[2]))
    }

    @Test fun nativeTextSplitAcrossPagesBecomesEvidenceOnlyAfterItsLastFragment() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val text = "Failure " + "\uD83E\uDDEA".repeat(1400)
        val source = JsonObject(
            log() + (
                "excerpts" to JsonArray(
                    listOf(
                        buildJsonObject {
                            put("line", 1)
                            put("start_offset", 0)
                            put("text", text)
                        }
                    )
                )
                )
        )
        val shown = views.present("scope", "github_ci", name, AgentToolResult("long-line", ToolResultContent.Json(source), false), args("logs"))
        val reconstruction = GitHubSavedEvidence.Reconstruction()
        val progress = GitHubCiReadProgress("Diagnose CI failures")
        var current = page(views, shown, "saved-result-consume-first")
        var pages = 0
        var acquired = 0
        do {
            val call = current.calls.single()
            val result = current.results.single()
            val value = requireNotNull(reconstruction.observe(requireNotNull(GitHubSavedEvidence.page(call, result))))
            val row = (value["excerpts"] as? JsonArray)?.firstOrNull() as? JsonObject
            val advanced = progress.observe(call, result) == true
            if (advanced) acquired++
            if (row?.get("text") != null) assertEquals(JsonPrimitive(text), row["text"])
            if (row?.get("text") == null) assertFalse(advanced)
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            pages++
            if (body["continuation_call"] == null) break
            current = page(views, result, "saved-result-consume-$pages", next = true)
        } while (pages < 32)
        assertTrue(pages in 2..31)
        assertEquals(1, acquired)
    }

    @Test fun reconstructedTextCannotFillGapsBorrowAnotherSourceOrSurviveConflictingOverlap() {
        fun fragment(offset: Int, text: String, total: Int = 11) = buildJsonObject {
            put("pointer", "/excerpts/0/text")
            put("offset", offset)
            put("total_characters", total)
            put("value", text)
        }
        fun page(fragment: JsonObject, source: String = "a".repeat(64)) = GitHubSavedEvidence.Page(
            GitHubSavedEvidence.Kind.CI_LOG,
            args("logs"),
            source,
            "b".repeat(64),
            buildJsonObject { put("fragments", JsonArray(listOf(fragment))) },
            GitHubSavedPageRange(0, 1, 1, "JSON_FRAGMENTS")
        )
        fun text(value: JsonObject?) = ((value?.get("excerpts") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("text")
        val reconstruction = GitHubSavedEvidence.Reconstruction()
        assertNull(text(reconstruction.observe(page(fragment(0, "hello ")))))
        assertNull(text(reconstruction.observe(page(fragment(6, "world"), source = "c".repeat(64)))))
        assertNull(text(reconstruction.observe(page(fragment(8, "rld")))))
        assertEquals(JsonPrimitive("hello world"), text(reconstruction.observe(page(fragment(3, "lo wo")))))
        assertEquals(JsonPrimitive("hello world"), text(reconstruction.observe(page(fragment(0, "hello ")))))
        assertNull(reconstruction.observe(page(fragment(7, "XX"))))
        assertNull(reconstruction.observe(page(fragment(0, "hello world"))))
        assertEquals(JsonPrimitive("hello world"), text(reconstruction.observe(page(fragment(0, "hello "), source = "c".repeat(64)))))
        val bounded = GitHubSavedEvidence.Reconstruction()
        assertNull(text(bounded.observe(page(fragment(0, "oversized", total = Int.MAX_VALUE)))))
        assertNull(text(bounded.observe(page(fragment(0, "hello ")))))
        assertNull(bounded.observe(page(fragment(6, "world", total = 12))))
    }

    @Test fun sourceTypeDigestScopeAndAttemptCannotBeBorrowedFromAnotherSavedResult() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val shown = views.present(
            "scope",
            "github_ci",
            name,
            AgentToolResult(
                "jobs-original",
                ToolResultContent.Json(
                    buildJsonObject {
                        put("head_sha", head)
                        put("run_id", 17)
                        put("run_attempt", 1)
                        put(
                            "jobs",
                            JsonArray(
                                (1..50).map {
                                    buildJsonObject {
                                        put("id", it)
                                        put("name", "job $it")
                                        put("status", "completed")
                                        put("conclusion", "success")
                                    }
                                }
                            )
                        )
                    }
                ),
                false
            ),
            args("jobs")
        )
        val exchange = page(views, shown, "saved-result-consume-jobs")
        val call = exchange.calls.single()
        val result = exchange.results.single()
        assertEquals(GitHubSavedEvidence.Kind.CI_JOBS, requireNotNull(GitHubSavedEvidence.page(call, result)).kind)
        val forgedType = result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("saved_view_evidence_kind" to JsonPrimitive("CI_LOG"))))
        assertNull(GitHubSavedEvidence.page(call, forgedType))
        val changedBody = result.copy(content = ToolResultContent.Json(JsonObject((result.content as ToolResultContent.Json).value.jsonObject + ("run_attempt" to JsonPrimitive(2)))))
        assertNull(GitHubSavedEvidence.page(call, changedBody))
        assertTrue(views.read("another-scope", "github_ci", name, call.arguments.getValue("view_cursor").jsonPrimitive.content, "wrong").isError)
    }

    @Test fun unreadSameSourceFragmentsBatchWithinTheAllowanceAndRetainAnExactCheckpoint() {
        val views = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val shown = views.present("scope", "github_ci", name, AgentToolResult("original", ToolResultContent.Json(log()), false), args("logs"))
        val first = page(views, shown, "saved-result-consume-first")
        val result = first.results.single()
        val digest = ToolResultDeliveryProof.digest(result.content)
        val pending = mapOf(result.callId to digest)
        val state = GitHubReplayRecovery.State(first.calls, first.results)
        val next = SavedPageReading.nextBatchRead(listOf(first), pending, listOf(tool), state, 8192, 8192)
        assertNotNull(next)
        assertEquals("ISSUED_UNREAD_RANGE", next?.localReadReason)
        assertFalse(next?.arguments == first.calls.single().arguments)
        assertNull(SavedPageReading.nextBatchRead(listOf(first), pending, listOf(tool), state, 256, 8192))
        val snapshot = requireNotNull(views.checkpoint("scope", result))
        val restored = GitHubResultViews(now = { 1000 }, pageBytes = 2048)
        val cursor = first.calls.single().arguments.getValue("view_cursor").jsonPrimitive.content
        assertTrue(restored.restore("scope", "github_ci", name, cursor, snapshot.second))
        val replay = restored.read("scope", "github_ci", name, cursor, "restored")
        assertEquals(requireNotNull(GitHubSavedEvidence.page(first.calls.single(), result)).identity, requireNotNull(GitHubSavedEvidence.page(first.calls.single().copy(callId = "restored"), replay)).identity)
        assertEquals(digest, ToolResultDeliveryProof.digest(replay.content))
        val notes = SavedPageReading.sources(listOf(first), mapOf(result.callId to digest))
        assertTrue(notes.toString().contains("CI_LOG"))
    }
}
