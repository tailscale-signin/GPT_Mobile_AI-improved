package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubGraphReadProgressTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun page(position: Int, timestamp: Int = 0): Pair<ProviderEvent.ToolCall, AgentToolResult> {
        val call = ProviderEvent.ToolCall("index-$position-$timestamp", "repository_graph", json("""{"action":"index","map_source":"phone","options":{"index_cursor":"phone-index:${"b".repeat(32)}:$position"}}"""))
        val receipt = json("""{"schema":"gptmobile.repository-graph.v1","call_id":"${call.callId}","action":"index","map_source":"phone","phase":"COMPLETED","repository_scope":"o/r","scope_hash":"${"c".repeat(64)}","source_head_sha":"${"a".repeat(40)}"}""")
        val body = json("""{"graph":{"repository":"o/r","branch":"main","commit_sha":"${"a".repeat(40)}","tree_sha":"${"d".repeat(40)}"},"prepared_through":$position,"index_cursor":"phone-index:${"b".repeat(32)}:$position","has_more":true,"total_paths":100,"observed_at_ms":$timestamp}""")
        return call to AgentToolResult(call.callId, ToolResultContent.Json(body), false, executionReceipt = receipt)
    }

    @Test fun durableFrontierAdvancesAcrossRestoreButRepeatedTimestampsDoNot() {
        val tracker = GitHubGraphReadProgress()
        val restored = GitHubGraphReadProgress()
        for (position in 0..6) {
            val (call, result) = page(position)
            assertTrue(tracker.observe(call, result) == true)
            assertTrue(restored.observe(call, result) == true)
        }
        for (timestamp in 1..5) {
            val (call, result) = page(6, timestamp)
            assertFalse(tracker.observe(call, result) == true)
            assertFalse(restored.observe(call, result) == true)
        }
        page(7).let { assertTrue(restored.observe(it.first, it.second) == true) }
    }

    @Test fun unboundWrongRevisionUnknownAndCursorOnlyChangesCannotCreateProgress() {
        val (call, result) = page(1)
        val receipt = requireNotNull(result.executionReceipt)
        val original = (result.content as ToolResultContent.Json).value.jsonObject
        for (invalid in listOf(
            result.copy(isError = true),
            result.copy(sharedResult = true),
            result.copy(executionReceipt = JsonObject(receipt - "scope_hash")),
            result.copy(executionReceipt = JsonObject(receipt + ("call_id" to JsonPrimitive("foreign")))),
            result.copy(executionReceipt = JsonObject(receipt + ("source_head_sha" to JsonPrimitive("e".repeat(40))))),
            result.copy(executionReceipt = JsonObject(receipt + ("repository_scope" to JsonPrimitive("o/foreign")))),
            result.copy(executionReceipt = JsonObject(receipt + ("index_outcome_unknown" to JsonPrimitive(true)))),
            result.copy(executionReceipt = JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true)))),
            result.copy(content = ToolResultContent.Json(JsonObject(original + ("source_current" to JsonPrimitive(false))))),
            result.copy(content = ToolResultContent.Json(JsonObject(original + ("selected_task_changed_during_operation" to JsonPrimitive(true))))),
            result.copy(content = ToolResultContent.Json(JsonObject(original + ("task_context" to json("""{"source_current":false}""")))))
        )) {
            assertFalse(GitHubGraphReadProgress().observe(call, invalid) == true)
        }
        val tracker = GitHubGraphReadProgress()
        assertTrue(tracker.observe(call, result) == true)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val changed = result.copy(content = ToolResultContent.Json(JsonObject(body + ("index_cursor" to JsonPrimitive("phone-index:${"b".repeat(32)}:2")))))
        assertFalse(tracker.observe(call, changed) == true)
    }

    @Test fun malformedFrontierCountersCannotCreateOrPoisonProgress() {
        val (call, result) = page(1)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val graph = body.getValue("graph").jsonObject
        fun withBody(value: JsonObject) = result.copy(content = ToolResultContent.Json(value))
        val tracker = GitHubGraphReadProgress()
        for (invalid in listOf(
            json("""{"prepared_through":"1"}"""),
            json("""{"prepared_through":2147483648}"""),
            json("""{"total_paths":-1}"""),
            json("""{"total_paths":{}}"""),
            json("""{"processing_complete":"true"}""")
        )) {
            assertFalse(tracker.observe(call, withBody(JsonObject(body + invalid))) == true)
        }
        val malformedGraph = JsonObject(graph + ("processed_files" to JsonPrimitive(-1)))
        assertFalse(tracker.observe(call, withBody(JsonObject(body + ("graph" to malformedGraph)))) == true)
        val empty = JsonObject(mapOf("graph" to graph))
        assertFalse(tracker.observe(call, withBody(empty)) == true)
        assertFalse(tracker.observe(call, result.copy(errorCode = "READ_DEADLINE")) == true)
        assertTrue(tracker.observe(call, result) == true)
        assertFalse(tracker.observe(call, result) == true)
        page(2).let { assertTrue(tracker.observe(it.first, it.second) == true) }
    }

    @Test fun nestedGraphStatusRetainsGenuineCachedPhoneProgress() {
        val (call, result) = page(0)
        val graph = (result.content as ToolResultContent.Json).value.jsonObject.getValue("graph").jsonObject
        fun status(fields: String) = result.copy(
            dispatched = false,
            content = ToolResultContent.Json(JsonObject(mapOf("graph" to JsonObject(graph + json(fields)))))
        )
        val tracker = GitHubGraphReadProgress()
        assertTrue(tracker.observe(call, status("""{"processed_files":0,"expected_files":0,"tree_complete":false}""")) == true)
        assertFalse(tracker.observe(call, status("""{"processed_files":0,"expected_files":0,"tree_complete":false}""")) == true)
        assertTrue(tracker.observe(call, status("""{"processed_files":0,"expected_files":10,"tree_complete":false}""")) == true)
        assertTrue(tracker.observe(call, status("""{"processed_files":0,"expected_files":10,"tree_complete":true}""")) == true)
        assertFalse(tracker.observe(call, status("""{"processed_files":0,"expected_files":10,"tree_complete":true}""")) == true)
    }

    @Test fun preparationAndCoverageCountersAdvanceIndependently() {
        val tracker = GitHubGraphReadProgress()
        fun observe(position: Int, processed: Int, expected: Int, omitPosition: Boolean = false): Boolean? {
            val (call, result) = page(position)
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            val graph = JsonObject(
                body.getValue("graph").jsonObject + mapOf(
                    "processed_files" to JsonPrimitive(processed),
                    "expected_files" to JsonPrimitive(expected)
                )
            )
            val fields = if (omitPosition) body - "prepared_through" - "index_cursor" else body
            return tracker.observe(call, result.copy(content = ToolResultContent.Json(JsonObject(fields + ("graph" to graph)))))
        }
        assertTrue(observe(50, 10, 20) == true)
        // Cached source preparation can advance while the cursor is unchanged or absent.
        assertTrue(observe(50, 11, 20) == true)
        assertFalse(observe(50, 11, 20, omitPosition = true) == true)
        assertTrue(observe(50, 12, 20, omitPosition = true) == true)
        // The inventory path count is not a denominator for supported source coverage.
        assertTrue(observe(50, 12, 21) == true)
        assertTrue(observe(51, 12, 21) == true)
        // Regressing or missing counters cannot reset independent high-water marks.
        assertFalse(observe(49, 10, 19) == true)
        assertFalse(observe(51, 12, 21) == true)
    }

    @Test fun phoneCursorRequiresItsOwnObservedPreparationPosition() {
        val (call, result) = page(1)
        val body = (result.content as ToolResultContent.Json).value.jsonObject
        val graph = JsonObject(body.getValue("graph").jsonObject + ("processed_files" to JsonPrimitive(1)))
        val missingPosition = JsonObject(body - "prepared_through" + ("graph" to graph))
        val tracker = GitHubGraphReadProgress()
        assertFalse(tracker.observe(call, result.copy(content = ToolResultContent.Json(missingPosition))) == true)
        assertTrue(tracker.observe(call, result) == true)
    }

    @Test fun bundleProgressRequiresNewSourceIntervalsOrIndividualIdentifiers() {
        val (initial, original) = page(1)
        val call = initial.copy(arguments = json("""{"action":"task_context_bundle","map_source":"phone"}"""))
        val receipt = JsonObject(requireNotNull(original.executionReceipt) + ("action" to JsonPrimitive("task_context_bundle")))
        val graph = (original.content as ToolResultContent.Json).value.jsonObject.getValue("graph")
        fun bundle(first: Int, last: Int, nodes: String = "", excerpt: Boolean = true) = original.copy(
            executionReceipt = receipt,
            content = ToolResultContent.Json(json("""{"graph":$graph,"nodes":[$nodes],"selected_ranges":[{"path":"src/A.kt","blob_sha":"${"f".repeat(40)}","start_line":$first,"end_line":$last${if (excerpt) ",\"excerpt\":\"source\"" else ",\"read_required\":true"}}]}"""))
        )
        val tracker = GitHubGraphReadProgress()
        assertTrue(tracker.observe(call, bundle(1, 10, """{"id":"A"},{"id":"B"}""")) == true)
        assertFalse(tracker.observe(call, bundle(1, 10, """{"id":"B"},{"id":"A"}""")) == true)
        assertFalse(tracker.observe(call, bundle(2, 9, """{"id":"A"}""")) == true)
        assertFalse(tracker.observe(call, bundle(1, 10)) == true)
        assertTrue(tracker.observe(call, bundle(11, 20)) == true)
        assertFalse(tracker.observe(call, bundle(4, 16)) == true)
        assertFalse(tracker.observe(call, bundle(21, 30, excerpt = false)) == true)
        assertTrue(tracker.observe(call, bundle(21, 30)) == true)
        assertFalse(tracker.observe(call, bundle(1, 30)) == true)
    }
}
