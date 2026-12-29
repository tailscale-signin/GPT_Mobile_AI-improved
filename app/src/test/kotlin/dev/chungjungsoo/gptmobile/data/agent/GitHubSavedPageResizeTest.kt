package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedPageResizeTest {
    private val name = "github_context"
    private val view = "636ed468-0b4b-4d13-890f-6f9ae885fbd1"
    private val tools = listOf(GitHubOperationTool.definition(name, name))

    @Test fun learnedDeliveredResizeSurvivesRestartAndReordersOnlyCurrentCompatibleIssuedPages() = runBlocking {
        var clock = 1000L
        var retained: JsonObject? = null
        val environment = GitHubSavedPageRecoveryMemory.Environment("1".repeat(64), "2".repeat(64), "3".repeat(40), "2026-03-10")
        fun memory(current: GitHubSavedPageRecoveryMemory.Environment = environment, snapshot: JsonObject? = retained) =
            GitHubSavedPageRecoveryMemory(current, snapshot, now = { clock }) { update -> retained = GitHubSavedPageRecoveryMemory.merge(retained, update) }
        val learned = memory()
        val original = page("original", 97, 192, 8192, bodyBytes = 8181)
        val history = mutableListOf(projected(original))
        val state = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results }, learned)
        val pending = state.pendingSavedPageDeliveries(history, emptyMap())
        val first = requireNotNull(state.restoreMissingPage(pending, history, tools, 2285))
        assertEquals("$view:97:4096", first.arguments.getValue("view_cursor").jsonPrimitive.content)
        val large = page(first.callId, 97, 130, 4096, bodyBytes = 4096)
        state.record(large.calls, large.results, live = true)
        history += large
        learned.flush()
        assertEquals(JsonPrimitive(0), learned.snapshot()["delivered_count"])
        // The fully framed private stage discovers a smaller actual allowance;
        // a native capture alone was not a successful recovery.
        assertTrue(requireNotNull(ToolReplayPreparation.minimumRequiredPairTokens(listOf(large), first.callId, ToolResultDeliveryProof.digest(large.results.single().content), ToolExchangeCompactor.RenderCache())) > 1300)
        state.deliveryRefused(mapOf(first.callId to ToolResultDeliveryProof.digest(large.results.single().content)), 1300)
        val stillOwed = state.pendingSavedPageDeliveries(history, emptyMap())
        val smaller = requireNotNull(state.restoreMissingPage(stillOwed, history, tools, 1300))
        assertEquals("$view:97:1536", smaller.arguments.getValue("view_cursor").jsonPrimitive.content)
        val small = page(smaller.callId, 97, 110, 1536, bodyBytes = 1500)
        state.record(small.calls, small.results, live = true)
        history += projected(small)
        learned.flush()
        assertEquals(JsonPrimitive(1), learned.snapshot()["failed_count"])
        assertEquals(JsonPrimitive(1), learned.snapshot()["captured_count"])
        val restartedMemory = memory()
        val restarted = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results }, restartedMemory)
        val wrongBody = mapOf(smaller.callId to "0".repeat(64))
        restarted.pendingSavedPageDeliveries(history, wrongBody)
        assertEquals(JsonPrimitive(0), restartedMemory.snapshot()["delivered_count"])
        clock++
        restarted.pendingSavedPageDeliveries(history, ToolResultDeliveryProof.capture(small.results))
        restartedMemory.flush()
        assertEquals(JsonPrimitive(1), restartedMemory.snapshot()["delivered_count"])
        assertEquals(JsonPrimitive(1), restartedMemory.snapshot()["failed_count"])
        assertEquals(2, requireNotNull(retained).getValue("cases").jsonArray.size)

        fun select(current: GitHubSavedPageRecoveryMemory = memory(), definitions: List<AgentToolDefinition> = tools, bytes: Int = 8181): ProviderEvent.ToolCall? {
            val later = projected(page("later-source", 97, 192, 8192, bodyBytes = bytes, source = "b".repeat(64)))
            val next = GitHubReplayRecovery.State(later.calls, later.results, current)
            return next.restoreMissingPage(next.pendingSavedPageDeliveries(listOf(later), emptyMap()), listOf(later), definitions, 2285)
        }
        assertEquals("$view:97:1536", select()?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        assertNull(select(definitions = emptyList()))
        for (changed in listOf(environment.copy(route = "4".repeat(64)), environment.copy(authority = "4".repeat(64)), environment.copy(appSource = "4".repeat(40)), environment.copy(apiVersion = "2027-01-01"))) {
            assertEquals("$view:97:4096", select(memory(changed))?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        }
        val changedSchema = tools.single().copy(inputSchema = JsonObject(tools.single().inputSchema + ("title" to JsonPrimitive("new native contract"))))
        assertEquals("$view:97:4096", select(definitions = listOf(changedSchema))?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        assertEquals("$view:97:4096", select(bytes = 6200)?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        val legacy = JsonObject(requireNotNull(retained) + ("cases" to JsonArray(requireNotNull(retained).getValue("cases").jsonArray.map { JsonObject(it.jsonObject - "observed_at_ms") })))
        assertEquals("$view:97:4096", select(memory(snapshot = legacy))?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        clock = 1000
        val futureDelivery = JsonObject(requireNotNull(retained) + ("cases" to JsonArray(requireNotNull(retained).getValue("cases").jsonArray.filter { it.jsonObject["outcome"] == JsonPrimitive("DELIVERED") })))
        assertEquals("$view:97:4096", select(memory(snapshot = futureDelivery))?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        clock += GitHubSavedPageRecoveryMemory.MAXIMUM_AGE_MILLIS
        assertEquals("$view:97:4096", select()?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        clock = 999
        assertEquals("$view:97:4096", select()?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
    }

    @Test fun captured8181BytePageUsesIssuedSmallerRangesWithin2285TokensAcrossRestarts() {
        // Sanitized shape of the captured 97..192 / 1303-fragment result. Keep
        // the observed serialized size and allowance without retaining its data.
        val original = page("original", 97, 192, 8192, bodyBytes = 8181)
        val originalContent = original.results.single().content
        assertEquals(8181, ToolHandoffReceipt.payload(originalContent).encodeToByteArray().size)
        assertTrue(requireNotNull(ToolReplayPreparation.minimumRequiredPairTokens(listOf(original), "original", ToolResultDeliveryProof.digest(originalContent), ToolExchangeCompactor.RenderCache())) > 2285)
        val history = mutableListOf(projected(original))
        val delivered = linkedMapOf<String, String>()
        var previousEnd = 97
        for (end in listOf(130, 164, 192)) {
            // Restore only compacted replay plus native receipts and delivery
            // witnesses; no in-memory planner or original result body survives.
            val state = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results })
            val pending = state.pendingSavedPageDeliveries(history, delivered)
            assertTrue("original" in pending)
            assertNotNull(state.owedPageSchema(pending, tools, history, pageBudget = 2285))
            val call = requireNotNull(state.restoreMissingPage(pending, history, tools, 2285))
            assertEquals("$view:$previousEnd:4096", call.arguments.getValue("view_cursor").jsonPrimitive.content)
            val child = page(call.callId, previousEnd, end, 4096, bodyBytes = 3000)
            assertEquals(call, child.calls.single())
            assertTrue(requireNotNull(ToolReplayPreparation.minimumRequiredPairTokens(listOf(child), call.callId, ToolResultDeliveryProof.digest(child.results.single().content), ToolExchangeCompactor.RenderCache())) <= 2285)
            history += child
            val awaiting = state.pendingSavedPageDeliveries(history, delivered)
            assertTrue("original" in awaiting)
            assertNull(state.restoreMissingPage(awaiting, history, tools, 2285))
            val compact = projected(child)
            assertTrue("original" in state.pendingSavedPageDeliveries(history, delivered + ToolResultDeliveryProof.capture(compact.results)))
            delivered += ToolResultDeliveryProof.capture(child.results)
            history[history.lastIndex] = compact
            previousEnd = end
        }
        val restored = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results })
        assertTrue(restored.pendingSavedPageDeliveries(history, delivered).isEmpty())
        assertFalse("original" in delivered)
        assertEquals(originalContent, original.results.single().content)
        assertEquals(3, delivered.size)
    }

    @Test fun gapsDuplicatePrefixesAndForeignSourceScopeOrCursorCannotDischargeOriginalRange() {
        val original = projected(page("original", 97, 192, 8192, bodyBytes = 8181))
        val first = page("first", 97, 130, 4096)
        val last = page("last", 164, 192, 4096)
        val repeated = page("duplicate", 97, 130, 4096)
        val middle = page("middle", 130, 164, 4096)
        for (invalid in listOf(
            last,
            repeated,
            page("foreign-source", 130, 192, 4096, source = "b".repeat(64)),
            page("foreign-scope", 130, 192, 4096, scope = "d".repeat(64)),
            middle.copy(calls = listOf(middle.calls.single().copy(arguments = buildJsonObject { put("view_cursor", "$view:131:4096") }))),
            middle.copy(results = listOf(middle.results.single().let { it.copy(executionReceipt = JsonObject(requireNotNull(it.executionReceipt) + ("saved_view_cursor_issued" to JsonPrimitive(false)))) })),
            middle.copy(results = listOf(middle.results.single().copy(isError = true, errorCode = "MUTATION_OUTCOME_UNKNOWN", dispatched = true)))
        )) {
            val history = listOf(original, projected(first), projected(invalid))
            val state = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results })
            val pending = state.pendingSavedPageDeliveries(history, ToolResultDeliveryProof.capture(first.results + invalid.results))
            assertTrue("original" in pending)
            val recovery = requireNotNull(state.restoreMissingPage(pending, history, tools, 2285))
            assertEquals("$view:130:4096", recovery.arguments.getValue("view_cursor").jsonPrimitive.content)
        }
    }

    @Test fun smallerRecoveryPreservesAuthorityUnknownBodyAndExistingAttemptBudgets() {
        val original = page("original", 97, 192, 8192, bodyBytes = 8181)
        val history = listOf(projected(original))
        val state = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results })
        val pending = state.pendingSavedPageDeliveries(history, emptyMap())
        assertNull(state.restoreMissingPage(pending, history, emptyList(), 2285))
        assertNull(state.restoreMissingPage(pending, history, tools, 1000))
        assertEquals("$view:97:1536", state.restoreMissingPage(pending, history, tools, 1200)?.arguments?.get("view_cursor")?.jsonPrimitive?.content)
        repeat(32) { index -> state.record(listOf(ProviderEvent.ToolCall("saved-result-consume-attempt-$index", name, buildJsonObject { put("view_cursor", "$view:97:1536") }))) }
        assertNull(state.restoreMissingPage(pending, history, tools, 2285))
        val legacy = history.single().let { it.copy(results = it.results.map { result -> result.copy(executionReceipt = JsonObject(requireNotNull(result.executionReceipt) - "saved_view_body_sha256")) }) }
        val child = page("covering-child", 97, 192, 4096)
        val unknown = GitHubReplayRecovery.State(legacy.calls, legacy.results)
        assertTrue("original" in unknown.pendingSavedPageDeliveries(listOf(legacy, child), ToolResultDeliveryProof.capture(child.results)))
    }

    @Test fun nativeSourceReaderPersistsRangeAndIssuedRecipesWithoutRefreshingSource() {
        val name = "github_read"
        val views = GitHubResultViews()
        val request = buildJsonObject { put("commit_sha", "a".repeat(40)) }
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Example.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("content", (1..300).joinToString("\n") { "fun behavior$it() = \"immutable source at line $it\"" })
                        }
                    )
                )
            )
        }
        val first = views.present("scope", name, name, AgentToolResult("source", ToolResultContent.Json(source), false), request)
        val body = requireNotNull(GitHubReplayRecovery.envelope(first.content))
        val cursor = body.getValue("recovery_options").jsonArray.last().jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val result = views.read("scope", name, name, cursor, "native-page")
        val receipt = requireNotNull(result.executionReceipt)
        val native = requireNotNull(GitHubReplayRecovery.envelope(result.content))
        assertFalse(result.isError)
        assertFalse(result.dispatched)
        assertEquals(GitHubSavedPageRange.fromPage(native), GitHubSavedPageRange.fromReceipt(receipt))
        assertNotNull(GitHubSavedPageRange.fromReceipt(receipt))
        assertEquals(native["recovery_options"], receipt["saved_view_recovery_options"])
        assertEquals(native["continuation_options"], receipt["saved_view_continuation_options"])
        assertEquals(ToolResultDeliveryProof.digest(result.content), receipt.getValue("saved_view_body_sha256").jsonPrimitive.content)
        assertEquals(GitHubEvidenceBook.digest(source.toString()), receipt.getValue("saved_view_source_sha256").jsonPrimitive.content)
    }

    @Test fun unavailableResizedChildRestoresItsExactPinnedSourceBeforeAnotherCapacityAcrossRestarts() {
        for (expiry in listOf(true, false)) {
            var clock = 0L
            val sourceName = "github_read"
            val sourceTools = listOf(GitHubOperationTool.definition(sourceName, sourceName))
            val views = GitHubResultViews(now = { clock })
            val request = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("commit_sha", "a".repeat(40))
                put(
                    "ranges",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", "A.kt")
                                put("start_line", 1)
                                put("end_line", 300)
                            }
                        )
                    )
                )
            }
            val source = buildJsonObject {
                put("commit_sha", "a".repeat(40))
                put(
                    "items",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("path", "A.kt")
                                put("sha", "b".repeat(40))
                                put("start_line", 1)
                                put("content", (1..300).joinToString("\n") { "fun behavior$it() = \"immutable source at line $it\"" })
                            }
                        )
                    )
                )
            }
            val first = views.present("scope", sourceName, sourceName, AgentToolResult("source", ToolResultContent.Json(source), false), request)
            val args = requireNotNull(GitHubReplayRecovery.envelope(first.content)).getValue("recovery_options").jsonArray.last().jsonObject.getValue("arguments").jsonObject
            val originalCall = ProviderEvent.ToolCall("original", sourceName, args)
            val originalResult = views.read("scope", sourceName, sourceName, args.getValue("view_cursor").jsonPrimitive.content, originalCall.callId)
            val snapshot = requireNotNull(views.checkpoint("scope", originalResult)).second
            val history = mutableListOf(projected(AgentToolExchange(listOf(originalCall), listOf(originalResult))))
            fun next(retained: List<AgentToolExchange> = history, authorized: List<AgentToolDefinition> = sourceTools): ProviderEvent.ToolCall? {
                val state = GitHubReplayRecovery.State(retained.flatMap { it.calls }, retained.flatMap { it.results })
                return state.restoreMissingPage(state.pendingSavedPageDeliveries(retained, emptyMap()), retained, authorized, 2285)
            }
            val child = requireNotNull(next())
            assertTrue(child.callId.startsWith("saved-result-consume-resize-"))
            val cursor = child.arguments.getValue("view_cursor").jsonPrimitive.content
            assertTrue(cursor.endsWith(":4096"))
            if (expiry) {
                clock += 10 * 60_000 + 1
            } else {
                repeat(33) { views.present("other-$it", sourceName, sourceName, AgentToolResult("evict-$it", ToolResultContent.Json(source), false), request) }
            }
            val missing = views.read("scope", sourceName, sourceName, cursor, child.callId)
            assertEquals("SAVED_VIEW_UNAVAILABLE", missing.errorCode)
            assertFalse(missing.dispatched)
            val nativeProof = requireNotNull(missing.executionReceipt)
            assertEquals(JsonPrimitive(expiry), nativeProof["saved_view_expired"])
            assertEquals(request, nativeProof.getValue("source_recovery_call").jsonObject.getValue("arguments"))
            // No original failure body or in-memory recovery state survives.
            val failure = AgentToolExchange(listOf(child), listOf(missing.copy(content = ToolResultContent.Text("Saved page unavailable."))))
            history += failure
            val restore = requireNotNull(next())
            assertEquals(cursor, GitHubReplayRecovery.sourceRestoreCursor(restore.callId))
            assertEquals(request, restore.arguments)
            assertNull(next(authorized = emptyList()))
            for (changed in listOf(
                nativeProof - "source_recovery_call",
                nativeProof + ("saved_view_source_hash" to JsonPrimitive("f".repeat(64))),
                nativeProof + ("saved_view_scope_hash" to JsonPrimitive("f".repeat(64))),
                nativeProof + ("saved_view_cursor_hash" to JsonPrimitive("f".repeat(64))),
                nativeProof + ("saved_view_cursor_issued" to JsonPrimitive(false)),
                nativeProof + ("requires_reconciliation" to JsonPrimitive(true))
            )) {
                assertNull(next(history.dropLast(1) + failure.copy(results = listOf(missing.copy(executionReceipt = JsonObject(changed))))))
            }
            assertNull(next(history.dropLast(1) + failure.copy(results = listOf(missing.copy(dispatched = true)))))
            assertNull(next(history.dropLast(1) + failure.copy(results = listOf(missing.copy(errorCode = "DISPATCH_OUTCOME_UNKNOWN")))))
            val attempted = (1..30).map { ProviderEvent.ToolCall("saved-result-consume-attempt-$it", sourceName, child.arguments) }
            val bounded = history + AgentToolExchange(attempted + restore, emptyList())
            assertNull(next(bounded))

            val restoredResult = AgentToolResult(restore.callId, ToolResultContent.Text("Pinned source restored."), false, executionReceipt = buildJsonObject { put("recovered_saved_view", true) })
            val restored = AgentToolExchange(listOf(restore), listOf(restoredResult))
            assertNull(next(history + restored.copy(results = listOf(restoredResult.copy(executionReceipt = buildJsonObject { put("recovered_saved_view", false) })))))
            assertNull(next(history + restored.copy(results = listOf(restoredResult.copy(isError = true, errorCode = "DISPATCH_OUTCOME_UNKNOWN")))))
            assertNull(next(history + restored.copy(calls = listOf(restore.copy(arguments = JsonObject(request + ("commit_sha" to JsonPrimitive("c".repeat(40)))))))))
            history += restored
            val retry = requireNotNull(next())
            assertEquals(child.callId + "-recovered", retry.callId)
            assertEquals(child.arguments, retry.arguments)
            assertNull(next(history + AgentToolExchange(listOf(retry), listOf(missing.copy(callId = retry.callId)))))
            // The durable store's source-hash/layout check is exercised by
            // GitHubSavedViewRecoveryTest. Here restore its exact native snapshot.
            assertTrue(views.restore("scope", sourceName, sourceName, cursor, snapshot))
            val local = views.read("scope", sourceName, sourceName, cursor, retry.callId)
            assertFalse(local.isError)
            assertFalse(local.dispatched)
            assertEquals(originalResult.executionReceipt?.get("saved_view_source_hash"), local.executionReceipt?.get("saved_view_source_hash"))
            history += AgentToolExchange(listOf(retry), listOf(local))
            val resumed = GitHubReplayRecovery.State(history.flatMap { it.calls }, history.flatMap { it.results })
            val pending = resumed.pendingSavedPageDeliveries(history, ToolResultDeliveryProof.capture(listOf(local)))
            val continuation = requireNotNull(resumed.restoreMissingPage(pending, history, sourceTools, 2285))
            assertEquals(GitHubSavedPageRange.fromReceipt(local.executionReceipt)?.end, GitHubSavedReadProgress.cursor(continuation.arguments)?.offset)
        }
    }

    private fun projected(exchange: AgentToolExchange): AgentToolExchange = exchange.copy(
        results = exchange.results.map {
            it.copy(content = requireNotNull(GitHubReplayRecovery.compact(it.content, 512)))
        }
    )

    private fun recipe(offset: Int, bytes: Int): JsonObject = buildJsonObject {
        put("tool", name)
        put("arguments", buildJsonObject { put("view_cursor", "$view:$offset:$bytes") })
    }

    @Test fun smallerIssuedPageAtTheSameOffsetReusesOnlyProvenTerminalDelivery() {
        val exchange = page("prior", 27, 86, 8192, total = 86)
        val call = exchange.calls.single()
        val prior = exchange.results.single()
        val request = call.copy(callId = "smaller", arguments = recipe(27, 1536).getValue("arguments").jsonObject)
        val proof = ToolResultDeliveryProof.capture(listOf(prior))
        val history = listOf(exchange)
        val state = GitHubSavedReadProgress()
        state.observe(history, proof)
        val resolved = state.advance(request, tools.single(), repairRepeatedProviderRead = true)
        assertEquals("ALREADY_DELIVERED_RANGE", resolved.localReadReason)
        val reused = requireNotNull(GitHubReplayRecovery.repeated(resolved, history, "reuse", proof))
        assertFalse(reused.dispatched)
        assertTrue(reused.sharedResult)
        val body = (reused.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("prior"), body["previous_call_id"])
        assertEquals(JsonPrimitive(86), body.getValue("covered_range").jsonObject["end"])
        assertFalse("recovery_call" in body)
        assertNull(GitHubSavedEvidence.page(resolved, reused))
        assertNull(GitHubDeliveredPage.reuse(request, history, proof))
        assertNull(GitHubDeliveredPage.reuse(resolved.copy(localReadReason = "EXPLICIT_REREAD"), history, proof))
        assertNull(GitHubDeliveredPage.reuse(resolved, history, emptyMap()))
        assertNull(GitHubDeliveredPage.reuse(resolved, history, mapOf("prior" to "f".repeat(64))))
        assertNull(GitHubDeliveredPage.reuse(resolved.copy(name = "github_context__other"), history, proof))
        assertNull(GitHubDeliveredPage.reuse(resolved.copy(arguments = recipe(27, 2048).getValue("arguments").jsonObject), history, proof))
        val partial = page("prior", 27, 86, 8192)
        assertNull(GitHubDeliveredPage.reuse(resolved, listOf(partial), ToolResultDeliveryProof.capture(partial.results)))
        val expired = prior.copy(executionReceipt = JsonObject(requireNotNull(prior.executionReceipt) + ("saved_view_expired" to JsonPrimitive(true))))
        assertNull(GitHubDeliveredPage.reuse(resolved, listOf(exchange.copy(results = listOf(expired))), proof))
    }

    @Test fun smallerPageCannotUseAnAmbiguousCallOrAChangedView() {
        val original = page("prior", 27, 86, 8192, total = 86)
        val request = original.calls.single().copy(
            callId = "smaller",
            localReadReason = "ALREADY_DELIVERED_RANGE",
            arguments = recipe(27, 1536).getValue("arguments").jsonObject
        )
        fun reuse(vararg history: AgentToolExchange): AgentToolResult? =
            GitHubDeliveredPage.reuse(request, history.toList(), ToolResultDeliveryProof.capture(history.flatMap { it.results }))

        assertNull(reuse(original, original))
        assertNull(reuse(original, original.copy(calls = emptyList())))
        assertNull(reuse(original, original.copy(results = emptyList())))
        assertNull(reuse(original, page("other", 27, 86, 8192, scope = "d".repeat(64), total = 86)))
        assertNull(reuse(page("other", 0, 27, 8192, source = "b".repeat(64), total = 86), original))
        assertNull(reuse(original, page("other", 0, 27, 8192, total = 87)))
        assertEquals("smaller", reuse(page("first", 0, 27, 8192, total = 86), original)?.callId)
    }

    private fun page(id: String, start: Int, end: Int, capacity: Int, bodyBytes: Int = 3000, source: String = "a".repeat(64), scope: String = "c".repeat(64), total: Int = 1303): AgentToolExchange {
        fun body(padding: String) = buildJsonObject {
            put("schema", "github.operation.v1")
            put("operation", name)
            put("local_page_complete", end == total)
            put(
                "fragments",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("pointer", "/records")
                            put("value", padding)
                        }
                    )
                )
            )
            put("fragment_offset", start)
            put("fragment_end", end)
            put("total_fragments", total)
            put("source_sha256", source)
            put("recovery_call", recipe(start, 1536))
            put("recovery_options", JsonArray(listOf(1536, 4096, 8192).map { recipe(start, it) }))
            if (end != total) {
                put("continuation_call", recipe(end, capacity))
                put("continuation_options", JsonArray(listOf(1536, 4096, 8192).map { recipe(end, it) }))
            }
        }
        val native = body("x".repeat(bodyBytes - body("").toString().encodeToByteArray().size))
        val content = ToolResultContent.Json(native)
        val call = ProviderEvent.ToolCall(id, name, buildJsonObject { put("view_cursor", "$view:$start:$capacity") })
        val receipt = buildJsonObject {
            put("saved_view_source_sha256", source)
            put("saved_view_source_hash", source)
            put("saved_view_scope_hash", scope)
            put("saved_view_cursor_hash", GitHubEvidenceBook.digest("github.saved-view.cursor.v1\u0000$view:$start:$capacity"))
            put("saved_view_cursor_issued", true)
            put("saved_view_owner_operation", name)
            put("saved_view_expired", false)
            put("saved_view_body_bytes", bodyBytes)
            put("saved_view_body_sha256", ToolResultDeliveryProof.digest(content))
            put("saved_view_page_range", requireNotNull(GitHubSavedPageRange.fromPage(native)).receipt())
            if (end == total) {
                put("saved_view_source_action", "changes")
                put("saved_view_source_arguments", buildJsonObject { put("action", "changes") })
                put("saved_view_evidence_kind", "OBSERVATION")
            }
            for (kind in listOf("recovery", "continuation")) {
                if ("${kind}_call" !in native) continue
                put("saved_view_${kind}_call", native.getValue("${kind}_call"))
                put("saved_view_${kind}_options", native.getValue("${kind}_options"))
            }
        }
        return AgentToolExchange(listOf(call), listOf(AgentToolResult(id, content, false, sharedResult = true, dispatched = false, executionReceipt = receipt)))
    }
}
