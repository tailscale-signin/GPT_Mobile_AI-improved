package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolReplayBoundedReceiptTest {
    @Test fun sixLargeDurableReceiptsUseCompactEnvelopesBeforeTheTotalReplayBudgetIsFull() = runTest {
        val original = batch()
        val cache = ToolExchangeCompactor.RenderCache()
        val digests = ToolResultDeliveryProof.capture(original.results, cache)
        val index = ToolReplayIndex()
        val replay = ToolReplayPreparation.prepare(listOf(original), 262_144, 1024, true, "Review the captured CI failures", cache = cache, index = index)
        assertTrue("This regression must exercise the former keepReplay fast path", replay.rawTokens < 262_144 * 9 / 10)
        assertEquals(original.calls, replay.exchanges.single().calls)
        assertEquals(6, replay.exchanges.single().results.size)
        assertTrue(replay.compactedTokens < 4096)
        for ((source, projected) in original.results.zip(replay.exchanges.single().results)) {
            val body = (projected.content as ToolResultContent.Json).value as JsonObject
            assertEquals(JsonPrimitive("github.evidence-summary.v1"), body["schema"])
            assertEquals(JsonPrimitive("tool-batch/${source.callId}"), body["receipt_reference"])
            assertEquals(JsonPrimitive(true), body["retained_original_complete"])
            assertEquals(JsonPrimitive(false), body["previously_delivered"])
            assertEquals(JsonPrimitive("UNCONFIRMED"), body["prior_delivery_scope"])
            assertTrue(ReplayContentEncoding.bytes(projected.content) <= 3072)
            assertSame(source.executionReceipt, projected.executionReceipt)
        }
        assertEquals(digests, ToolResultDeliveryProof.capture(original.results, cache))
        assertEquals(0, cache.retainedCharacters())
        index.releaseOptionalMemory()
        assertEquals(digests, ToolResultDeliveryProof.capture(original.results, cache))
    }

    @Test fun reservationsFollowActualProjectionWorkAndDoNotShrinkAnOwedExactPage() {
        val batch = batch()
        val modest = ToolReplayAllocation.estimate(listOf(batch), 32_000, 1024, true)
        val maximum = ToolReplayAllocation.estimate(listOf(batch), 262_144, 1024, true)
        assertEquals(modest, maximum)
        assertTrue(maximum < 2 * 1024 * 1024)
        val required = ToolResultDeliveryProof.capture(listOf(batch.results.first()))
        val withRequired = ToolReplayAllocation.estimate(listOf(batch), 262_144, 1024, true, required)
        assertTrue(withRequired > maximum + 500_000)
        val ordinary = ToolReplayAllocation.estimate(listOf(batch), 262_144, 1024, false)
        assertTrue(ordinary > withRequired)
    }

    @Test fun requestedProofKeepsItsExactBodyAndRecoveryIdentityWithoutClaimingPriorDelivery() = runTest {
        val original = batch()
        val expected = ToolResultDeliveryProof.capture(listOf(original.results.first()))
        val replay = ToolReplayPreparation.prepare(listOf(original), 262_144, 1024, true, "Inspect the first captured source", requiredSavedPageDigests = expected)
        val sent = replay.exchanges.flatMap { it.results }
        assertEquals(expected, ToolResultDeliveryProof.capture(sent.filter { it.callId in expected }))
        assertSame(original.results.first().content, sent.first().content)
        assertFalse(sent.first().sharedResult)
        assertEquals(original.calls, replay.exchanges.single().calls)
        assertTrue(sent.drop(1).all { ReplayContentEncoding.bytes(it.content) < 3072 })
    }

    @Test fun nativePageReceiptsReserveTheirFullBytesBeforeAnyDeliveryAcknowledgement() {
        val original = batch()
        val source = original.results.first()
        val native = source.copy(
            executionReceipt = JsonObject(
                source.executionReceipt.orEmpty() + buildJsonObject {
                    put("saved_view_cursor_issued", true)
                    put("saved_view_body_bytes", ReplayContentEncoding.bytes(source.content))
                }
            )
        )
        assertFalse(ToolReplayPreparation.hasDurableProjection(native))
        val withPage = original.copy(results = listOf(native) + original.results.drop(1))
        assertTrue(ToolReplayAllocation.estimate(listOf(withPage), 262_144, 1024, true) > ToolReplayAllocation.estimate(listOf(original), 262_144, 1024, true) + 500_000)
        assertSame(source.content, native.content)
    }

    @Test fun anUnbackedRecoveryRecipeCannotTriggerEarlyCompactionOrDiscountItsWorkingSet() = runTest {
        val original = batch()
        val unbacked = original.copy(
            results = original.results.map { result ->
                val body = (result.content as ToolResultContent.Json).value as JsonObject
                result.copy(
                    content = ToolResultContent.Json(
                        JsonObject(
                            body + (
                                "recovery_call" to buildJsonObject {
                                    put("tool", "github_ci")
                                    put("arguments", buildJsonObject { put("view_cursor", "unconfirmed-view:0:8192") })
                                }
                                )
                        )
                    ),
                    executionReceipt = null
                )
            }
        )
        assertTrue(unbacked.results.none(ToolReplayPreparation::hasDurableProjection))
        assertEquals(ToolReplayAllocation.estimate(listOf(unbacked), 262_144, 1024, false), ToolReplayAllocation.estimate(listOf(unbacked), 262_144, 1024, true))
        val replay = ToolReplayPreparation.prepare(listOf(unbacked), 262_144, 1024, true, "Read these original observations")
        assertTrue(replay.rawTokens < 262_144 * 9 / 10)
        assertEquals(unbacked.calls, replay.exchanges.single().calls)
        assertEquals(unbacked.results.map { it.content }, replay.exchanges.single().results.map { it.content })
    }

    private fun batch(): AgentToolExchange {
        val calls = (1..6).map { index ->
            ProviderEvent.ToolCall(
                "receipt-$index",
                "github_ci",
                buildJsonObject {
                    put("action", "logs")
                    put("job_id", index)
                    put("commit_sha", "a".repeat(40))
                }
            )
        }
        val results = calls.map { call ->
            val source = ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("operation", "github_ci")
                    put("data", "captured source ${call.callId}\n" + "evidence ".repeat(8800))
                }
            )
            AgentToolResult(
                call.callId,
                source,
                false,
                executionReceipt = buildJsonObject {
                    put("retained_original_complete", true)
                    put("source_result_sha256", ReplayContentEncoding.observe(source).sha256)
                    put(
                        "semantic_summary",
                        buildJsonObject {
                            put("schema", "github.semantic-summary.v1")
                            put("operation", "github_ci")
                            put("source_sha256", ReplayContentEncoding.observe(source).sha256)
                            put("finding", "Captured failing CI job ${call.callId}; full log remains in its original receipt.")
                        }
                    )
                }
            )
        }
        return AgentToolExchange(calls, results)
    }
}
