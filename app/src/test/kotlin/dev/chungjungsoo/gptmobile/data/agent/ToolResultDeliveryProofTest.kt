package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultDeliveryProofTest {
    @Test fun cachedPayloadDigestsMatchDurableProofForTextAndStructuredPages() {
        val cache = ToolExchangeCompactor.RenderCache()
        for (content in listOf(
            ToolResultContent.Text("Bounded source 😀\n\t\"quoted\""),
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("content", "Bounded source 😀\n\t\"quoted\"")
                }
            )
        )) {
            assertEquals(ToolResultDeliveryProof.digest(content), ToolResultDeliveryProof.digest(content, cache))
            assertEquals(ToolResultDeliveryProof.digest(content), ToolResultDeliveryProof.digest(content, cache))
        }
        assertEquals(2, cache.retainedMeasurements())
    }

    @Test fun optionalAssistUsesOnlyTheRoomLeftAfterAnExactPageAndItsReadingNotes() = kotlinx.coroutines.test.runTest {
        val cache = ToolExchangeCompactor.RenderCache()
        val call = ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap()))
        val source = AgentToolResult(call.callId, ToolResultContent.Text("exact source"), false, optionalAssistKey = "annotation")
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(source)))
        val metadata = listOf(buildJsonObject { put("note", "extra context ".repeat(100)) })
        for (noteBytes in listOf(null, 128)) {
            val raw = SavedPageReading.project(exchanges, null, noteBytes)
            val budget = SavedPageReading.projectionTokens(raw, cache)
            val (tight, tokens) = SavedPageReading.providerProjection(exchanges, null, noteBytes, budget, cache) { it.copy(assistMetadata = metadata) }
            assertEquals(budget, tokens)
            assertEquals(raw, tight)
            val (ample, annotatedTokens) = SavedPageReading.providerProjection(exchanges, null, noteBytes, budget + 4096, cache) { it.copy(assistMetadata = metadata) }
            assertTrue(annotatedTokens > budget)
            val delivered = ample.single().results.single()
            assertEquals(metadata, delivered.assistMetadata)
            assertEquals(source.content, delivered.content)
            assertEquals(raw.single().results.single().savedPageReading, delivered.savedPageReading)
            val (resumed, resumedTokens) = SavedPageReading.providerProjection(ample, null, noteBytes, budget, cache) { it }
            assertEquals(raw, resumed)
            assertEquals(budget, resumedTokens)
        }
    }

    @Test fun proofBindsOnlyTheDeliveredBodyAndRejectsFailedOrDifferentProjections() {
        val source = AgentToolResult("page", ToolResultContent.Text("delivered"), false, retainedContent = ToolResultContent.Text("unread original"))
        val proof = ToolResultDeliveryProof.capture(listOf(source))
        assertEquals(1, proof.size)
        assertTrue(ToolResultDeliveryProof.matches(source, proof))
        assertFalse(ToolResultDeliveryProof.matches(source.copy(content = requireNotNull(source.retainedContent)), proof))
        assertFalse(ToolResultDeliveryProof.matches(source.copy(isError = true), proof))
        assertTrue(ToolResultDeliveryProof.capture(listOf(source.copy(isError = true))).isEmpty())
    }

    @Test fun mandatoryTaskStateAndRunnerInstructionsSurviveOptionalAssistReplacementAndTightReplay() = kotlinx.coroutines.test.runTest {
        val call = ProviderEvent.ToolCall("read", "github_read", JsonObject(emptyMap()))
        val memory = buildJsonObject {
            put("schema", "github.continuation-control.v1")
            put("decisions", "Keep the exact accepted choice.")
        }
        val instruction = buildJsonObject {
            put("schema", "github.runner-instruction.v1")
            put("instruction", "Finish from retained evidence.")
        }
        val required = listOf(memory, instruction)
        val source = AgentToolResult(call.callId, ToolResultContent.Text("Exact saved source"), false, optionalAssistKey = "annotation", assistMetadata = required)
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(source)))
        val cache = ToolExchangeCompactor.RenderCache()
        val budget = SavedPageReading.projectionTokens(exchanges, cache)
        val optional = buildJsonObject { put("note", "Optional model notes ".repeat(100)) }
        val (ample, _) = SavedPageReading.providerProjection(exchanges, null, null, budget + 4096, cache) { it.copy(assistMetadata = listOf(optional)) }
        assertEquals(required + optional, ample.single().results.single().assistMetadata)
        val (tight, used) = SavedPageReading.providerProjection(ample, null, null, budget, cache) { it }
        assertEquals(exchanges, tight)
        assertEquals(budget, used)
        val (overCapacity, actual) = SavedPageReading.providerProjection(ample, null, null, 1, cache) { it }
        assertEquals(exchanges, overCapacity)
        assertTrue(actual > 1)
        assertEquals(ToolResultDeliveryProof.digest(source.content), ToolResultDeliveryProof.digest(tight.single().results.single().content))
    }

    @Test fun captureIsBoundedAndRetainsTheNewestSuccessfulResults() {
        val results = (0..ToolResultDeliveryProof.MAX_RESULTS).map { AgentToolResult("page-$it", ToolResultContent.Text("page $it"), false) }
        val proof = ToolResultDeliveryProof.capture(results)
        assertEquals(ToolResultDeliveryProof.MAX_RESULTS, proof.size)
        assertFalse("page-0" in proof)
        assertTrue(ToolResultDeliveryProof.matches(results.last(), proof))
        assertTrue(proof.values.all(ToolResultDeliveryProof::valid))
    }

    @Test fun aConsumedRecoveryWrapperKeepsItsUnreadOffsetAndCannotClaimFullDelivery() {
        val arguments = buildJsonObject { put("view_cursor", "retained:50:1536") }
        val call = ProviderEvent.ToolCall("page", "github_context", arguments)
        val content = ToolResultContent.Json(
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("replay_compacted", true)
                put("previously_delivered", false)
                put("recovery_required", true)
                put(
                    "continuation_call",
                    buildJsonObject {
                        put("tool", "github_context")
                        put("arguments", arguments)
                    }
                )
                put("unverified_preview", "omitted source".repeat(300))
            }
        )
        val result = AgentToolResult(call.callId, content, false)
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(result)))
        val consumed = ToolResultDeliveryProof.qualifiedConsumed(exchanges, setOf(call.callId), ToolResultDeliveryProof.capture(listOf(result)))
        assertTrue(consumed.isEmpty())
        val replay = ToolExchangeCompactor.compact(exchanges, 1024, 512, consumed)
        val body = requireNotNull(GitHubReplayRecovery.envelope(replay.single().results.single().content))
        assertEquals(JsonPrimitive(false), body["previously_delivered"])
        assertEquals(arguments, (body["continuation_call"] as JsonObject)["arguments"])
        assertTrue(body["prior_delivery_scope"] != JsonPrimitive("FULL_RESULT"))
    }

    @Test fun exactDeliveryOfGenericProjectionDoesNotConsumeTheOriginalEvidence() {
        val call = ProviderEvent.ToolCall("source", "github_context", JsonObject(emptyMap()))
        val original = ToolResultContent.Json(
            buildJsonObject {
                put("path", "src/Feature.kt")
                put("content", "source text 🚀".repeat(4000))
            }
        )
        val projected = ToolResultEnvelope.compact(original, 512)
        val result = AgentToolResult(call.callId, projected, false, retainedContent = original)
        val delivered = ToolResultDeliveryProof.capture(listOf(result))
        assertTrue(ToolResultDeliveryProof.matches(result, delivered))
        assertEquals(JsonPrimitive(true), ((projected as ToolResultContent.Json).value as JsonObject)["projection_only"])
        assertTrue(ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), delivered).isEmpty())
    }

    @Test fun observationAndNativeCompactWrappersKeepTheirRecoveryEligible() {
        val bodies = listOf(
            buildJsonObject { put("observationTruncated", true) },
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("projection", "COMPACT")
            },
            buildJsonObject {
                put("schema", "github.operation.v1")
                put("original_available_via_recovery", true)
            }
        )
        val call = ProviderEvent.ToolCall("page", "github_context", JsonObject(emptyMap()))
        for (body in bodies) {
            val result = AgentToolResult(call.callId, ToolResultContent.Json(body), false)
            val delivered = ToolResultDeliveryProof.capture(listOf(result))
            assertTrue(ToolResultDeliveryProof.matches(result, delivered))
            assertTrue(ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), delivered).isEmpty())
        }
    }

    @Test fun replayAndObservationTextExcerptsDoNotQualifyAsCompleteDelivery() {
        val call = ProviderEvent.ToolCall("text", "read_url", JsonObject(emptyMap()))
        val original = AgentToolResult(call.callId, ToolResultContent.Text("Source text 🚀 ".repeat(2000)), false)
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(original)))
        val compacted = ToolExchangeCompactor.compact(exchanges, 1024, 256).single().results.single()
        val excerpt = ToolObservationRetention.bound(original, 512)
        assertTrue(ToolExchangeCompactor.isTextExcerpt(compacted.content))
        assertTrue(ToolExchangeCompactor.isTextExcerpt(excerpt.content))
        for (result in listOf(compacted, excerpt)) {
            val delivered = ToolResultDeliveryProof.capture(listOf(result))
            assertTrue(ToolResultDeliveryProof.matches(result, delivered))
            assertTrue(ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), delivered).isEmpty())
        }
        val delivered = ToolResultDeliveryProof.capture(listOf(original))
        assertEquals(setOf(call.callId), ToolResultDeliveryProof.qualifiedConsumed(exchanges, setOf(call.callId), delivered))
    }

    @Test fun genericTextProjectionCannotProveSourceDelivery() {
        val call = ProviderEvent.ToolCall("text", "read_url", JsonObject(emptyMap()))
        val projections = listOf(
            buildJsonObject { put("projection_only", true) }.toString(),
            buildJsonObject { put("observationTruncated", true) }.toString()
        )
        for (text in projections) {
            val result = AgentToolResult(call.callId, ToolResultContent.Text(text), false)
            val delivered = ToolResultDeliveryProof.capture(listOf(result))
            assertTrue(ToolResultDeliveryProof.matches(result, delivered))
            assertTrue(ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), delivered).isEmpty())
        }
        val complete = AgentToolResult(call.callId, ToolResultContent.Text("""{"content":"complete 😀"}"""), false)
        val delivered = ToolResultDeliveryProof.capture(listOf(complete))
        assertEquals(setOf(call.callId), ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(complete))), setOf(call.callId), delivered))
    }

    @Test fun unboundedStructuredTextCannotEarnEvenAnExactProjectionReceipt() {
        val call = ProviderEvent.ToolCall("text", "read_url", JsonObject(emptyMap()))
        for (text in listOf(
            """{"content":"${"x".repeat(256 * 1024)}"}""",
            """{"content":${"[".repeat(65)}0${"]".repeat(65)}}""",
            "[".repeat(65) + "0" + "]".repeat(65)
        )) {
            val result = AgentToolResult(call.callId, ToolResultContent.Text(text), false)
            val supplied = mapOf(call.callId to ToolResultDeliveryProof.digest(result.content))
            assertTrue(ToolResultDeliveryProof.capture(listOf(result)).isEmpty())
            assertFalse(ToolResultDeliveryProof.matches(result, supplied))
            assertTrue(ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), supplied).isEmpty())
        }
    }

    @Test fun eitherReconciliationReceiptSpellingBlocksSuccessfulBodyAcknowledgement() {
        val original = AgentToolResult("call", ToolResultContent.Text("Body returned"), false)
        val proof = ToolResultDeliveryProof.capture(listOf(original))
        for (key in listOf("requires_reconciliation", "requiresReconciliation")) {
            val uncertain = original.copy(executionReceipt = buildJsonObject { put(key, true) })
            assertFalse(ToolResultDeliveryProof.matches(uncertain, proof))
            assertTrue(ToolResultDeliveryProof.capture(listOf(uncertain)).isEmpty())
        }
        assertTrue(ToolResultDeliveryProof.matches(original, proof))
    }

    @Test fun exactNativePartialPageMayQualifyItsOwnDeliveredScope() {
        val call = ProviderEvent.ToolCall("page", "github_context", JsonObject(emptyMap()))
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("evidence_complete", false)
                    put("has_more", true)
                    put("next_cursor", "issued:next")
                }
            ),
            false
        )
        val delivered = ToolResultDeliveryProof.capture(listOf(result))
        assertEquals(setOf(call.callId), ToolResultDeliveryProof.qualifiedConsumed(listOf(AgentToolExchange(listOf(call), listOf(result))), setOf(call.callId), delivered))
    }

    @Test fun anExactlyDeliveredSemanticSummaryQualifiesOnlyItsOwnScope() {
        val call = ProviderEvent.ToolCall("summary", "github_context", JsonObject(emptyMap()))
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.evidence-summary.v1")
                    put(
                        "semantic_summary",
                        buildJsonObject {
                            put("schema", "github.semantic-summary.v1")
                            put("commit_sha", "a".repeat(40))
                        }
                    )
                    put("prior_delivery_scope", "UNCONFIRMED")
                    put("previously_delivered", false)
                }
            ),
            false
        )
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(result)))
        val consumed = ToolResultDeliveryProof.qualifiedConsumed(exchanges, setOf(call.callId), ToolResultDeliveryProof.capture(listOf(result)))
        assertEquals(setOf(call.callId), consumed)
        val replay = ToolExchangeCompactor.compact(exchanges, 1024, 512, consumed)
        val body = requireNotNull(GitHubReplayRecovery.envelope(replay.single().results.single().content))
        assertEquals(JsonPrimitive(true), body["previously_delivered"])
        assertEquals(JsonPrimitive("SEMANTIC_SUMMARY"), body["prior_delivery_scope"])
    }
}
