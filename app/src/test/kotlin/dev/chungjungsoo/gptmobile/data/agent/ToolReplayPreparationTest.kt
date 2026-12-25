package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolReplayPreparationTest {
    @Test fun countdownsExpireBeforeReplayWithoutChangingSourceBodiesOrIndependentInstructions() = runTest {
        val history = mutableListOf<AgentToolExchange>()
        val durable = instruction()
        for (remaining in listOf(12, 11, 8, 7, 4, 3, 2, 1)) {
            SavedPageInstruction.retireCountdown(history)
            val call = ProviderEvent.ToolCall("page-$remaining", "github_read", buildJsonObject { put("view_cursor", "view:$remaining:1536") })
            val body = ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("operation", "github_read")
                    put("content", "x".repeat(1380))
                }
            )
            val result = AgentToolResult(
                call.callId,
                body,
                false,
                dispatched = false,
                sharedResult = true,
                executionReceipt = buildJsonObject {
                    put("saved_view_cursor_issued", true)
                    put("saved_view_body_bytes", body.value.toString().length)
                },
                assistMetadata = if (history.isEmpty()) listOf(durable) else emptyList()
            )
            val wrapped = requireNotNull(SavedPageInstruction.append(result, ToolBudgetPolicy.buildWrapUpPrompt(remaining), countdown = true))
            history += AgentToolExchange(listOf(call), listOf(wrapped))
            val required = ToolResultDeliveryProof.capture(listOf(result))
            val replay = ToolReplayPreparation.prepare(history, 1400, 512, true, "Review saved source", requiredSavedPageDigests = required)
            assertTrue(replay.compactedTokens <= 1400)
            val sent = replay.exchanges.flatMap { it.results }
            assertEquals(body, sent.single { it.callId == call.callId }.content)
            assertTrue(durable in sent.flatMap { it.assistMetadata })
            assertEquals(wrapped.assistMetadata.last(), replay.requiredAnnotations.single { it != durable })
        }
        SavedPageInstruction.retireCountdown(history)
        assertEquals(listOf(durable), history.flatMap { it.results }.flatMap { it.assistMetadata })
    }

    @Test fun owedPageRequiresOriginalCallAndResultFramingAsWellAsItsBody() {
        val cache = ToolExchangeCompactor.RenderCache()
        val page = exchange("x".repeat(1527), emptyList())
        val result = page.results.single()
        val digest = ToolResultDeliveryProof.capture(page.results, cache).getValue(result.callId)
        val bodyTokens = cache.measure(result.content).tokens
        assertEquals(509, bodyTokens)
        val pairTokens = requireNotNull(ToolReplayPreparation.minimumRequiredPairTokens(listOf(page), result.callId, digest, cache))
        assertTrue(pairTokens > 544)
        assertTrue(pairTokens > bodyTokens)
        val required = instruction()
        val control = ReplayControl(null, listOf(required))
        val framed = ToolReplayPreparation.retainRequiredAnnotations(listOf(page), listOf(required))
        val measured = SavedPageReading.projectionTokens(framed, cache)
        assertTrue(measured > pairTokens)
        assertEquals(measured, ToolReplayPreparation.minimumRequiredPairTokens(listOf(page), result.callId, digest, cache, control))
        assertEquals(null, ToolReplayPreparation.minimumRequiredPairTokens(listOf(page), result.callId, "0".repeat(64), cache))
        assertEquals(null, ToolReplayPreparation.minimumRequiredPairTokens(listOf(page, page), result.callId, digest, cache))
    }

    @Test fun exactSinglePageRefitRecoversACompactedOwedBodyWithinTheOriginalAllowance() = runTest {
        val cache = ToolExchangeCompactor.RenderCache()
        val required = instruction()
        val pageCall = ProviderEvent.ToolCall("owed-page", "github_context", buildJsonObject { put("action", "commits") })
        val page = AgentToolExchange(listOf(pageCall), listOf(AgentToolResult(pageCall.callId, ToolResultContent.Text("original page ".repeat(100)), false)))
        val pending = exchange("Pending result remains intact.", listOf(required))
        val original = listOf(page, pending)
        val expected = ToolResultDeliveryProof.capture(page.results, cache)
        val omitted = page.copy(results = page.results.map { it.copy(content = ToolResultContent.Text("compacted")) })
        val current = listOf(omitted, pending)
        val allowance = SavedPageReading.projectionTokens(original, cache)
        val fitted = ToolReplayPreparation.restoreSingleRequiredPage(
            original,
            current to SavedPageReading.projectionTokens(current, cache),
            expected,
            allowance,
            cache,
            setOf(pageCall.callId) + pending.calls.map { it.callId },
            ReplayControl(null, listOf(required))
        )
        assertTrue(fitted.second <= allowance)
        assertEquals(pageCall, fitted.first.flatMap { it.calls }.single { it.callId == pageCall.callId })
        assertEquals(expected, ToolResultDeliveryProof.capture(fitted.first.flatMap { it.results }.filter { it.callId == pageCall.callId }, cache))
        assertTrue(required in fitted.first.flatMap { it.results }.flatMap { it.assistMetadata })
        assertEquals(pending.results.single().content, fitted.first.flatMap { it.results }.single { it.callId == pending.results.single().callId }.content)
    }

    @Test fun exactSinglePageRefitCannotInventDigestOrRaiseAllowance() = runTest {
        val cache = ToolExchangeCompactor.RenderCache()
        val page = exchange("original page ".repeat(100), emptyList())
        val id = page.calls.single().callId
        val current = listOf(page.copy(results = page.results.map { it.copy(content = ToolResultContent.Text("compacted")) }))
        val projection = current to SavedPageReading.projectionTokens(current, cache)
        val exact = ToolResultDeliveryProof.capture(page.results, cache)
        for ((expected, allowance) in listOf(mapOf(id to "0".repeat(64)) to 10_000, exact to projection.second)) {
            val fitted = ToolReplayPreparation.restoreSingleRequiredPage(
                listOf(page),
                projection,
                expected,
                allowance,
                cache,
                setOf(id),
                ReplayControl(null, emptyList())
            )
            assertEquals(projection, fitted)
        }
    }

    @Test fun measuredRefitFitsTheReportedTenTokenOverrunWithoutRaisingTheCeiling() = runTest {
        assertReportedBudgetFits(2998, 10)
    }

    @Test fun measuredRefitFitsTheReportedOneTokenOverrunWithoutRaisingTheCeiling() = runTest {
        assertReportedBudgetFits(3121, 1)
    }

    @Test fun reportedSmallReplayAllowanceStillRetainsThePendingPairAndMandatoryControl() = runTest {
        val cache = ToolExchangeCompactor.RenderCache()
        val required = instruction()
        fun pair(id: String, text: String, metadata: List<JsonObject> = emptyList()): AgentToolExchange {
            val call = ProviderEvent.ToolCall(id, "workspace_read", buildJsonObject { put("path", "$id.kt") })
            return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text(text), false, assistMetadata = metadata)))
        }
        val historical = listOf(pair("first-observation", "Retained historical result.", listOf(required)), pair("second-observation", "Another retained observation."))
        val probe = pair("pending-observation", "x")
        val fixed = SavedPageReading.projectionTokens(historical + probe, cache)
        val pending = pair("pending-observation", "x".repeat(1 + (824 - fixed) * 3))
        val history = historical + pending
        assertEquals(3, history.size)
        assertEquals(824, SavedPageReading.projectionTokens(history, cache))

        val replay = prepare(history, 704, cache = cache)
        assertTrue("The reported 704-token ceiling includes the serialized control and source: ${replay.compactedTokens}", replay.compactedTokens <= 704)
        assertTrue(pending.calls.single() in replay.exchanges.flatMap { it.calls })
        assertTrue(required in replay.exchanges.flatMap { it.results }.flatMap { it.assistMetadata })
        val final = SavedPageReading.providerProjection(replay.exchanges, null, null, 704, cache) { it }
        assertEquals(replay.compactedTokens, final.second)
        assertTrue(final.second <= 704)
        val exact = ToolResultDeliveryProof.capture(final.first.flatMap { it.results })
        history.flatMap { it.results }.forEach { original ->
            val projected = final.first.flatMap { it.results }.singleOrNull { it.callId == original.callId }
            if (projected?.content != original.content) assertFalse(ToolResultDeliveryProof.matches(original, exact))
        }
        assertEquals(824, SavedPageReading.projectionTokens(history, cache))
    }

    @Test fun reportedSmallAllowanceNeverRewritesAnIrreduciblePendingBatch() = runTest {
        val calls = (1..3).map { index ->
            ProviderEvent.ToolCall("pending-$index", "github_write", buildJsonObject { put("exact_proposal", "original $index ".repeat(100)) })
        }
        val results = calls.map { call ->
            AgentToolResult(call.callId, ToolResultContent.Text("The remote outcome is unknown."), true, errorCode = "TOOL_OUTCOME_UNKNOWN")
        }
        val history = listOf(AgentToolExchange(calls, results))
        val replay = prepare(history, 704)
        assertTrue(replay.compactedTokens > 704)
        assertEquals(calls, replay.exchanges.single().calls)
        assertEquals(results.map { it.errorCode }, replay.exchanges.single().results.map { it.errorCode })
        assertTrue(replay.exchanges.single().results.all { it.isError })
        assertTrue(ToolResultDeliveryProof.capture(replay.exchanges.single().results).isEmpty())
        assertEquals(results, history.single().results)
    }

    @Test fun resultFramingIsReservedBeforeItsBodyInsteadOfEvictingTheWholePendingObservation() {
        val original = exchange("qualified source ".repeat(500), emptyList())
        val replay = ToolExchangeCompactor.compact(listOf(original), 256, 256)
        assertTrue(ToolExchangeCompactor.estimateTokens(replay) <= 256)
        assertEquals(original.calls, replay.single().calls)
        val body = (replay.single().results.single().content as ToolResultContent.Text).text
        assertTrue(body.contains("qualified source"))
        assertTrue(body.contains("shortened"))
        assertFalse(ToolExchangeCompactor.isReplayPlaceholder(replay.single().results.single().content))
    }

    @Test fun evictedHistoricalPairsCannotHideThePendingResultsRemainingWrapperCost() = runTest {
        val allowance = 1000
        val required = buildJsonObject {
            put("schema", "github.runner-instruction.v1")
            put("instruction", "required ".repeat(180))
        }
        val pending = exchange("source ".repeat(300), listOf(required))
        val oldCall = ProviderEvent.ToolCall("historical", "workspace_read", JsonObject(emptyMap()))
        val historical = AgentToolExchange(listOf(oldCall), listOf(AgentToolResult(oldCall.callId, ToolResultContent.Text("past ".repeat(30)), false)))
        val history = listOf(historical, pending)
        val cache = ToolExchangeCompactor.RenderCache()
        assertTrue(ToolExchangeCompactor.estimateTokens(history, cache) <= allowance)
        assertTrue(SavedPageReading.projectionTokens(listOf(pending), cache) > allowance)
        val replay = ToolReplayPreparation.prepare(history, allowance, allowance, false, null, cache = cache)
        assertTrue(replay.compactedTokens <= allowance)
        assertTrue(replay.exchanges.flatMap { it.calls }.contains(pending.calls.single()))
        assertTrue(replay.exchanges.flatMap { it.results }.any { required in it.assistMetadata })
        assertTrue(replay.exchanges.flatMap { it.results }.single { it.callId == pending.results.single().callId }.content != pending.results.single().content)
    }

    @Test fun sourceCompactionRebindsInstructionsAndAnsweredChoicesFromAnEvictedCarrier() = runTest {
        val choice = decision("The selected PR branch.")
        val required = instruction()
        val historicalCall = ProviderEvent.ToolCall("historical-control", "workspace_read", buildJsonObject { put("path", "retired source ".repeat(700)) })
        val historical = AgentToolExchange(
            listOf(historicalCall),
            listOf(AgentToolResult(historicalCall.callId, ToolResultContent.Text("Old source evidence."), false, assistMetadata = listOf(memory(choice), required)))
        )
        val pending = exchange("qualified source ".repeat(250), emptyList())
        val history = listOf(historical, pending)
        val replay = prepare(history, 900, githubTask = true)
        assertTrue(replay.compactedTokens <= 900)
        assertFalse(replay.exchanges.flatMap { it.calls }.any { it.callId == historicalCall.callId })
        assertEquals(pending.calls, replay.exchanges.single().calls)
        val annotations = replay.exchanges.flatMap { it.results }.flatMap { it.assistMetadata }
        assertTrue(required in annotations)
        assertEquals(listOf(choice), (annotations.single { it["schema"] == JsonPrimitive("github.continuation-control.v1") }["decisions"] as JsonArray).toList())
        assertEquals(listOf(memory(choice), required), historical.results.single().assistMetadata)
        assertFalse(ToolResultDeliveryProof.matches(pending.results.single(), ToolResultDeliveryProof.capture(replay.exchanges.flatMap { it.results })))
    }

    @Test fun privateReplayAndFinalCarrierFilteringRetainTheOriginalNormalizedControl() = runTest {
        fun page(id: String): AgentToolExchange {
            val call = ProviderEvent.ToolCall(id, "workspace_read", JsonObject(emptyMap()))
            return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, ToolResultContent.Text("Exact source for $id."), false)))
        }
        val first = page("first-page")
        val second = page("second-page")
        val oldChoice = decision("The obsolete branch.")
        val latestChoice = decision("The selected PR branch.")
        val older = page("older-choice").let { it.copy(results = it.results.map { result -> result.copy(assistMetadata = listOf(memory(oldChoice))) }) }
        val newest = page("accepted-control").let { it.copy(results = it.results.map { result -> result.copy(assistMetadata = listOf(memory(latestChoice), instruction())) }) }
        val original = prepare(listOf(older, first, second, newest), 1800, githubTask = true)
        val control = ReplayControl(original.continuationMemory, original.requiredAnnotations)
        val privateReplay = ToolReplayPreparation.prepare(
            listOf(first, second),
            1200,
            512,
            true,
            null,
            requiredSavedPageDigests = ToolResultDeliveryProof.capture(first.results + second.results),
            retainedControl = control
        )
        assertEquals(original.continuationMemory, privateReplay.continuationMemory)
        assertTrue(privateReplay.compactedTokens <= 1200)
        assertTrue(privateReplay.exchanges.flatMap { it.results }.any { instruction() in it.assistMetadata })
        val filtered = privateReplay.exchanges.filter { it.calls.single().callId == "first-page" }
        val carried = ToolReplayPreparation.retainRequiredAnnotations(filtered, control.requiredAnnotations)
        val (wire, tokens) = SavedPageReading.providerProjection(
            carried,
            null,
            null,
            1200,
            ToolExchangeCompactor.RenderCache(),
            protectedCallIds = setOf("first-page"),
            continuationMemory = privateReplay.continuationMemory
        ) { it }
        assertTrue(tokens <= 1200)
        assertEquals(first.calls, wire.single().calls)
        assertEquals(ToolResultDeliveryProof.capture(first.results), ToolResultDeliveryProof.capture(wire.single().results))
        val annotations = wire.single().results.single().assistMetadata
        assertTrue(instruction() in annotations)
        assertEquals(listOf(latestChoice), (annotations.single { it["schema"] == JsonPrimitive("github.continuation-control.v1") }["decisions"] as JsonArray).toList())
        assertFalse(annotations.any { it.toString().contains("The obsolete branch.") })
    }

    @Test fun escapingAndAnsweredChoicesAreMeasuredBeforeAProviderRound() = runTest {
        val choice = buildJsonObject {
            put("tool", "github_decide")
            put("question", "Which branch?")
            put("user_answer", "The selected PR branch.")
            put("cancelled", false)
        }
        val memory = buildJsonObject {
            put("schema", "github.continuation-control.v1")
            put("decisions", JsonArray(listOf(choice)))
        }
        val history = listOf(exchange("line\n\t\"quoted\"\\path😀".repeat(500), listOf(memory, instruction())))
        val cache = ToolExchangeCompactor.RenderCache()
        val replay = prepare(history, 1500, githubTask = true, cache = cache)
        val (wire, actual) = SavedPageReading.providerProjection(replay.exchanges, null, null, 1500, cache) { it }
        assertTrue(actual <= 1500)
        assertEquals(actual, replay.compactedTokens)
        assertEquals(history.single().calls, wire.single().calls)
        val annotations = wire.single().results.single().assistMetadata
        assertEquals(listOf(choice), (annotations.single { it["schema"] == JsonPrimitive("github.continuation-control.v1") }["decisions"] as JsonArray).toList())
        assertTrue(instruction() in annotations)
        assertTrue(ToolResultDeliveryProof.capture(history.flatMap { it.results }) != ToolResultDeliveryProof.capture(wire.flatMap { it.results }))
    }

    @Test fun optionalAnnotationsYieldBeforeAnExactBodyOrMandatoryInstruction() = runTest {
        val required = instruction()
        val source = exchange("Exact source remains untouched.", listOf(required))
        val cache = ToolExchangeCompactor.RenderCache()
        val allowance = SavedPageReading.projectionTokens(listOf(source), cache)
        val optional = buildJsonObject { put("model_note", "Optional annotation ".repeat(500)) }
        val history = listOf(source.copy(results = source.results.map { it.copy(optionalAssistKey = "pending", assistMetadata = it.assistMetadata + optional) }))
        val replay = prepare(history, allowance, cache = cache)
        assertEquals(allowance, replay.compactedTokens)
        assertEquals(source.results.single().content, replay.exchanges.single().results.single().content)
        assertEquals(listOf(required), replay.exchanges.single().results.single().assistMetadata)
        assertEquals(ToolResultDeliveryProof.capture(source.results), ToolResultDeliveryProof.capture(replay.exchanges.single().results))
    }

    @Test fun irreducibleInvocationAndUnknownOutcomeRemainBlockedAndUnacknowledged() = runTest {
        val arguments = buildJsonObject {
            put("expected_head", "a".repeat(40))
            put("payload", "exact proposal ".repeat(500))
        }
        val call = ProviderEvent.ToolCall("unknown-write", "github_write", arguments)
        val result = AgentToolResult(
            call.callId,
            ToolResultContent.Text("The remote write outcome is unknown."),
            true,
            errorCode = "TOOL_OUTCOME_UNKNOWN",
            executionReceipt = buildJsonObject { put("requires_reconciliation", true) },
            assistMetadata = listOf(instruction())
        )
        val history = listOf(AgentToolExchange(listOf(call), listOf(result)))
        val replay = prepare(history, 128)
        assertTrue(replay.compactedTokens > 128)
        assertEquals(listOf(call), replay.exchanges.single().calls)
        val retained = replay.exchanges.single().results.single()
        assertTrue(retained.isError)
        assertEquals(result.errorCode, retained.errorCode)
        assertEquals(result.executionReceipt, retained.executionReceipt)
        assertEquals(result.assistMetadata, retained.assistMetadata)
        assertTrue(ToolResultDeliveryProof.capture(listOf(retained)).isEmpty())
    }

    @Test fun anUnfitSavedBodyCannotAcquireItsOriginalDeliveryDigest() = runTest {
        val original = exchange("Exact page content ".repeat(700), listOf(instruction()))
        val expected = ToolResultDeliveryProof.capture(original.results)
        val replay = ToolReplayPreparation.prepare(
            listOf(original),
            maxReplayTokens = 256,
            maxResultTokens = 512,
            githubTask = false,
            taskRequest = null,
            requiredSavedPageDigests = expected
        )
        assertFalse(ToolResultDeliveryProof.matches(original.results.single(), ToolResultDeliveryProof.capture(replay.exchanges.flatMap { it.results })))
        assertEquals(expected, ToolResultDeliveryProof.capture(original.results))
        assertEquals(original.calls, replay.exchanges.single().calls)
    }

    private suspend fun assertReportedBudgetFits(allowance: Int, excess: Int) {
        val cache = ToolExchangeCompactor.RenderCache()
        val instruction = instruction()
        val empty = exchange("", listOf(instruction))
        val fixed = ToolExchangeCompactor.estimateTokens(listOf(empty), cache)
        val probe = listOf(exchange("x x x ", listOf(instruction)))
        val overhead = SavedPageReading.projectionTokens(probe, cache) - ToolExchangeCompactor.estimateTokens(probe, cache)
        val length = (allowance - overhead + excess - fixed) * 3
        val text = "x ".repeat((length + 1) / 2).take(length)
        val original = exchange(text, listOf(instruction))
        val history = listOf(original)
        assertTrue(ToolExchangeCompactor.estimateTokens(history, cache) <= allowance)
        assertEquals(allowance + excess, SavedPageReading.projectionTokens(history, cache))

        val replay = prepare(history, allowance, cache = cache)
        val (wire, actual) = SavedPageReading.providerProjection(replay.exchanges, null, null, allowance, cache) { it }
        assertTrue("The unchanged $allowance-token ceiling must include the provider wrapper: $actual", actual <= allowance)
        assertEquals(actual, replay.compactedTokens)
        assertEquals(original.calls, wire.single().calls)
        assertEquals(listOf(instruction), wire.single().results.single().assistMetadata)
        assertEquals(text, (original.results.single().content as ToolResultContent.Text).text)
        assertTrue((wire.single().results.single().content as ToolResultContent.Text).text.contains("shortened"))
        assertFalse(ToolResultDeliveryProof.matches(original.results.single(), ToolResultDeliveryProof.capture(wire.single().results)))
    }

    private suspend fun prepare(
        history: List<AgentToolExchange>,
        allowance: Int,
        githubTask: Boolean = false,
        cache: ToolExchangeCompactor.RenderCache = ToolExchangeCompactor.RenderCache()
    ) = ToolReplayPreparation.prepare(history, allowance, 512, githubTask, null, cache = cache)

    private fun exchange(text: String, metadata: List<JsonObject>): AgentToolExchange {
        val call = ProviderEvent.ToolCall("retained-read", "workspace_read", JsonObject(emptyMap()))
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text(text), false, assistMetadata = metadata)))
    }

    private fun decision(answer: String) = buildJsonObject {
        put("tool", "github_decide")
        put("question", "Which branch?")
        put("user_answer", answer)
        put("cancelled", false)
    }

    private fun memory(choice: JsonObject) = buildJsonObject {
        put("schema", "github.continuation-control.v1")
        put("decisions", JsonArray(listOf(choice)))
    }

    private fun instruction() = buildJsonObject {
        put("schema", "github.runner-instruction.v1")
        put("instruction", "Finish from retained evidence; keep unverified claims qualified.")
    }
}
