package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.RepositoryGraphSummary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphReplayTest {
    private fun observation() = buildJsonObject {
        put("commit_sha", "a".repeat(40))
        put("repository", "owner/repository")
        put("has_more", true)
        put("index_cursor", "issued-index-cursor")
        put("coverage_complete", false)
        put(
            "selected_ranges",
            JsonArray(
                listOf(
                    buildJsonObject {
                        put("path", "src/CaptionClock.kt")
                        put("blob_sha", "b".repeat(40))
                        put("start_line", 42)
                        put("end_line", 104)
                        put("excerpt", "captured original source ".repeat(200))
                    }
                )
            )
        )
        put("test_candidates", JsonArray(listOf(JsonPrimitive("tests/CaptionClockTest.kt"))))
    }

    @Test fun retainedLegacyGraphRehydratesStructuralContextForTheCurrentQuestion() {
        val arguments = buildJsonObject { put("action", "task_context_bundle") }
        val call = ProviderEvent.ToolCall("graph", "repository_graph__selected", arguments)
        val original = AgentToolResult(call.callId, ToolResultContent.Json(observation()), false)
        val exchange = AgentToolExchange(listOf(call), listOf(original))
        val replay = ToolExchangeCompactor.compact(listOf(exchange), 1400, 512, consumedCallIds = setOf(call.callId), taskRequest = "Investigate CaptionClock timing")
        val projected = (replay.single().results.single().content as ToolResultContent.Json).value.jsonObject
        val summary = projected.getValue("semantic_summary").jsonObject
        assertEquals(JsonPrimitive("repository_graph"), summary["operation"])
        assertEquals(JsonPrimitive("a".repeat(40)), summary["commit_sha"])
        assertEquals(JsonPrimitive(false), summary["coverage_complete"])
        assertEquals(JsonPrimitive("issued-index-cursor"), summary["index_cursor"])
        assertTrue(summary.toString().contains("CaptionClock.kt"))
        assertFalse(summary.toString().contains("captured original source"))
        assertEquals(JsonPrimitive(false), summary["source_read_verified"])
        assertEquals(JsonPrimitive(false), summary["test_candidates_are_execution"])
        assertEquals(exchange.calls, replay.single().calls)
        assertTrue(ToolExchangeCompactor.estimateTokens(replay) <= 1400)
    }

    @Test fun graphSummaryRetainsItsOriginalCaptureWithoutClaimingARefreshOrFullDelivery() {
        val arguments = buildJsonObject { put("action", "status") }
        val summary = RepositoryGraphSummary.from(arguments, observation(), 1234)
        val call = ProviderEvent.ToolCall("graph", "repository_graph__selected", arguments)
        val original = AgentToolResult(call.callId, ToolResultContent.Json(observation()), false, executionReceipt = buildJsonObject { put("semantic_summary", summary) })
        val replay = ToolExchangeCompactor.compact(listOf(AgentToolExchange(listOf(call), listOf(original))), 1400, 512)
        val projected = (replay.single().results.single().content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(false), projected["previously_delivered"])
        assertEquals(JsonPrimitive("UNCONFIRMED"), projected["prior_delivery_scope"])
        assertEquals(JsonPrimitive(1234), projected.getValue("semantic_summary").jsonObject["captured_at_epoch_ms"])
        assertEquals(JsonPrimitive("CAPTURED_OBSERVATION"), projected.getValue("semantic_summary").jsonObject["freshness"])
    }

    @Test fun aNewIntentRanksRetainedGraphPathsWithoutRenewingCaptureOrLosingUnknownIndexState() {
        val arguments = buildJsonObject { put("action", "task_context_bundle") }
        val source = JsonObject(
            observation() + buildJsonObject {
                put(
                    "selected_ranges",
                    JsonArray(
                        (1..12).map { index ->
                            buildJsonObject {
                                put("path", if (index == 12) "src/PlaybackEpochClock.kt" else "src/Unrelated$index.kt")
                                put("blob_sha", "b".repeat(40))
                                put("start_line", 1)
                                put("end_line", 100)
                                put("excerpt", "retained source ".repeat(100))
                            }
                        }
                    )
                )
                put("index_checkpoint", buildJsonObject { put("index_outcome_unknown", true) })
            }
        )
        val call = ProviderEvent.ToolCall("graph", "repository_graph__selected", arguments)
        val prior = RepositoryGraphSummary.from(arguments, source, 1234)
        val original = AgentToolResult(call.callId, ToolResultContent.Json(source), false, executionReceipt = buildJsonObject { put("semantic_summary", prior) })
        val replay = ToolExchangeCompactor.compact(
            listOf(AgentToolExchange(listOf(call), listOf(original))),
            1400,
            512,
            consumedCallIds = setOf(call.callId),
            taskRequest = "Investigate PlaybackEpochClock timing"
        )
        val summary = (replay.single().results.single().content as ToolResultContent.Json).value.jsonObject.getValue("semantic_summary").jsonObject
        assertTrue(summary.toString().contains("PlaybackEpochClock.kt"))
        assertFalse(summary.toString().contains("retained source"))
        assertEquals(JsonPrimitive(1234), summary["captured_at_epoch_ms"])
        assertEquals(JsonPrimitive("CAPTURED_OBSERVATION"), summary["freshness"])
        assertEquals(JsonPrimitive(true), summary["index_outcome_unknown"])
        assertEquals(JsonPrimitive(false), summary["coverage_complete"])
        assertEquals(JsonPrimitive(false), summary["source_read_verified"])
        assertTrue(summary.toString().length <= 1200)
    }
}
