package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSourceDeliveryProgressTest {
    private val name = "github_read__selected"
    private val definition = GitHubOperationTool.definition("github_read", name)

    private fun initialSource(lines: Int = 70): Pair<ProviderEvent.ToolCall, AgentToolResult> {
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Small.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("content", (1..lines).joinToString("\n", postfix = "\n") { "val line$it = \"immutable source content with simple original ASCII symbols and locations\"" })
                        }
                    )
                )
            )
        }
        val call = ProviderEvent.ToolCall("initial-source", name, buildJsonObject { put("commit_sha", "a".repeat(40)) })
        val result = GitHubResultViews().present("scope", "github_read", name, AgentToolResult(call.callId, ToolResultContent.Json(source), false), call.arguments)
        return call to result
    }

    private fun oldHistory() = AgentToolExchange(
        listOf(ProviderEvent.ToolCall("old", "external_read", JsonObject(emptyMap()))),
        listOf(AgentToolResult("old", ToolResultContent.Text("old content ".repeat(2500)), false))
    )

    @Test fun explicitFullSourceSkipsEnvelopeBoilerplateAndPreservesEveryRequestedLine() = runTest {
        val content = (25..72).joinToString("\n", postfix = "\n") { "fun behavior$it() = \"requested implementation source at line $it\"" }
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put("schema_metadata", "Redundant wrapper documentation ".repeat(140))
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Full.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 25)
                            put("content", content)
                        }
                    )
                )
            )
        }
        val call = ProviderEvent.ToolCall(
            "full-source",
            name,
            buildJsonObject {
                put("commit_sha", "a".repeat(40))
                put("response_detail", "full")
            }
        )
        val views = GitHubResultViews()
        val upstream = AgentToolResult(call.callId, ToolResultContent.Json(source), false)
        val native = views.present("scope", "github_read", name, upstream, call.arguments)
        val page = (native.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), page["source_page"])
        assertEquals(JsonPrimitive(true), page["local_page_complete"])
        assertEquals(JsonPrimitive(25), page.getValue("items").jsonArray.single().jsonObject["start_line"])
        assertEquals(JsonPrimitive(72), page.getValue("items").jsonArray.single().jsonObject["end_line"])
        assertEquals(content, page.getValue("items").jsonArray.single().jsonObject.getValue("content").jsonPrimitive.content)
        assertEquals(upstream.content, native.retainedContent)
        assertTrue(page.toString().encodeToByteArray().size <= 8192)
        val replay = ToolReplayPreparation.prepare(listOf(oldHistory(), AgentToolExchange(listOf(call), listOf(native))), 4000, 512, true, "Read the full requested implementation")
        assertEquals(native.content, replay.exchanges.flatMap { it.results }.single { it.callId == call.callId }.content)
        assertTrue(replay.compactedTokens <= 4000)
        // Full metadata remains retrievable from the same immutable source view.
        val originalCursor = page.getValue("original_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val original = views.read("scope", "github_read", name, originalCursor, "original-envelope")
        assertFalse(original.isError)
        assertTrue(original.content.toString().contains("schema_metadata"))
    }

    @Test fun pendingSmallNativeSourceUsesAvailableReplayBeforeOldHistory() = runTest {
        val (call, native) = initialSource()
        val body = (native.content as ToolResultContent.Json).value.jsonObject
        assertTrue(body.toString().encodeToByteArray().size in 4096..8192)
        assertEquals(JsonPrimitive(true), body["local_page_complete"])
        val exchange = AgentToolExchange(listOf(call), listOf(native))
        val replay = ToolReplayPreparation.prepare(listOf(oldHistory(), exchange), 4000, 512, true, "Read the immutable source file")
        assertTrue(replay.rawTokens > 4000)
        assertTrue(replay.compactedTokens <= 4000)
        val onWire = replay.exchanges.flatMap { it.results }.single { it.callId == call.callId }
        assertEquals(native.content, onWire.content)
        assertTrue(ToolResultDeliveryProof.matches(native, ToolResultDeliveryProof.capture(listOf(onWire))))
        assertEquals(null, GitHubReplayRecovery.nextSavedRead(replay.exchanges, listOf(definition), 512, admittedReplayTokens = 4000))
    }

    @Test fun aSmallerRoundDefersTheInitialSourceWithoutAcknowledgingItsUnreadSuffix() = runTest {
        val (call, native) = initialSource(200)
        val exchange = AgentToolExchange(listOf(call), listOf(native))
        val body = (native.content as ToolResultContent.Json).value.jsonObject
        val originalArguments = body.getValue("recovery_options").jsonArray.last().jsonObject.getValue("arguments").jsonObject
        val repeated = ProviderEvent.ToolCall("saved-result-consume-repeat", name, originalArguments)
        val replay = ToolReplayPreparation.prepare(listOf(oldHistory(), exchange), 1200, 512, true, "Read the immutable source file")
        assertTrue(replay.compactedTokens <= 1200)
        val onWire = replay.exchanges.flatMap { it.results }.single { it.callId == call.callId }
        assertFalse(native.content == onWire.content)
        val progress = GitHubSavedReadProgress()
        progress.observe(listOf(exchange), ToolResultDeliveryProof.capture(listOf(onWire)))
        assertEquals(repeated, progress.advance(repeated, definition))
        val recovery = requireNotNull(GitHubReplayRecovery.nextSavedRead(replay.exchanges, listOf(definition), 512, admittedReplayTokens = 1200))
        assertEquals(requireNotNull(GitHubSavedReadProgress.cursor(originalArguments)).offset, requireNotNull(GitHubSavedReadProgress.cursor(recovery.arguments)).offset)
        assertTrue(requireNotNull(GitHubSavedReadProgress.cursor(recovery.arguments)).bytes <= (1200 - 512) * 3)
        val fitting = ToolReplayPreparation.prepare(listOf(oldHistory(), exchange), 4000, 512, true, "Read the immutable source file")
        val exact = fitting.exchanges.flatMap { it.results }.single { it.callId == call.callId }
        assertEquals(native.content, exact.content)
        progress.observe(listOf(exchange), ToolResultDeliveryProof.capture(listOf(exact)))
        assertEquals(body.getValue("continuation_call").jsonObject.getValue("arguments"), progress.advance(repeated, definition).arguments)
    }

    @Test fun automaticPlanningSkipsSmallCursorsInsideAPreviouslyDeliveredFullPage() {
        val (call, native) = initialSource()
        val body = (native.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), body["local_page_complete"])
        val history = listOf(AgentToolExchange(listOf(call), listOf(native)))
        val compacted = native.copy(content = requireNotNull(GitHubReplayRecovery.compact(native.content, 1536)))
        val replay = listOf(AgentToolExchange(listOf(call), listOf(compacted)))
        val state = GitHubReplayRecovery.State()
        fun next() = GitHubReplayRecovery.nextSavedRead(replay, listOf(definition), 512, state, admittedReplayTokens = 4000)
        val cursor = requireNotNull(next())
        state.observeDelivered(history, ToolResultDeliveryProof.capture(listOf(compacted)))
        assertEquals(cursor, next())
        state.observeDelivered(history, ToolResultDeliveryProof.capture(listOf(native)))
        assertEquals(null, next())
        val explicit = cursor.copy(callId = "explicit-reread")
        assertEquals(explicit.arguments, state.advanceSavedRead(explicit, definition).arguments)
        assertFalse(state.exhausted())
    }

    @Test fun initialSourceReservationIsExactPendingAndBounded() {
        val (call, native) = initialSource()
        fun allowances(result: AgentToolResult, actual: ProviderEvent.ToolCall = call) = GitHubReplayRecovery.savedPageResultAllowances(
            listOf(AgentToolExchange(listOf(actual), listOf(result))),
            emptySet(),
            4000,
            512
        )
        assertTrue(allowances(native).containsKey(call.callId))
        val body = (native.content as ToolResultContent.Json).value.jsonObject
        val receipt = requireNotNull(native.executionReceipt)
        val proof = receipt.getValue("initial_source_page").jsonObject
        for (invalid in listOf(
            native.copy(executionReceipt = JsonObject(receipt - "initial_source_page")),
            native.copy(content = ToolResultContent.Json(JsonObject(body + ("commit_sha" to JsonPrimitive("c".repeat(40)))))),
            native.copy(executionReceipt = JsonObject(receipt + ("initial_source_page" to JsonObject(proof + ("body_bytes" to JsonPrimitive(8193)))))),
            native.copy(executionReceipt = JsonObject(receipt + ("saved_view_source_sha256" to JsonPrimitive("d".repeat(64))))),
            native.copy(executionReceipt = JsonObject(receipt + ("requires_reconciliation" to JsonPrimitive(true)))),
            native.copy(sharedResult = true),
            native.copy(combinedWorkBudgetExhausted = true)
        )) {
            assertTrue(allowances(invalid).isEmpty())
        }
        assertTrue(allowances(native.copy(callId = "other"), call.copy(callId = "other")).isEmpty())
        assertTrue(allowances(native, call.copy(arguments = buildJsonObject { put("commit_sha", "f".repeat(40)) })).isEmpty())
        val exchange = AgentToolExchange(listOf(call), listOf(native))
        assertTrue(GitHubReplayRecovery.savedPageResultAllowances(listOf(exchange), setOf(call.callId), 4000, 512).isEmpty())
        assertTrue(GitHubReplayRecovery.savedPageResultAllowances(listOf(exchange), emptySet(), 1200, 512).isEmpty())
        assertTrue(GitHubReplayRecovery.savedPageResultAllowances(listOf(exchange, oldHistory()), emptySet(), 4000, 512).isEmpty())
    }

    @Test fun sourceDeliveryTraversesUnicodeRangesThroughProjectionAcknowledgementAndRestart() = runTest {
        val originals = listOf("src/First.kt", "src/Second.kt").associateWith { path ->
            (1..42).joinToString("\n", postfix = "\n") { line -> "val line$line = \"captured $path source café 🍁 字 at the same immutable revision\"" }
        }
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put(
                "items",
                JsonArray(
                    originals.map { (path, content) ->
                        buildJsonObject {
                            put("path", path)
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("content", content)
                        }
                    }
                )
            )
        }
        var views = GitHubResultViews()
        val native = views.present("scope", "github_read", name, AgentToolResult("initial", ToolResultContent.Json(source), false))
        val initial = ProviderEvent.ToolCall("initial", name, buildJsonObject { put("commit_sha", "a".repeat(40)) })
        val compacted = native.copy(content = requireNotNull(GitHubReplayRecovery.compact(native.content, 1536)))
        val first = requireNotNull(GitHubReplayRecovery.nextSavedRead(listOf(AgentToolExchange(listOf(initial), listOf(compacted))), listOf(definition), 3000, admittedReplayTokens = 1200))
        // Per-result capacity alone would offer 8 KiB. The actual round cannot admit it.
        assertTrue(requireNotNull(GitHubSavedReadProgress.cursor(first.arguments)).bytes <= (1200 - 512) * 3)
        var call = first
        var progress = GitHubReplayRecovery.State()
        val delivered = mutableListOf<AgentToolExchange>()
        val digests = mutableMapOf<String, String>()
        val collected = originals.keys.associateWith { StringBuilder() }
        var pages = 0
        while (true) {
            val cursor = requireNotNull(GitHubSavedReadProgress.cursor(call.arguments))
            val read = views.read("scope", "github_read", name, cursor.value, call.callId)
            assertFalse(read.isError)
            val exchange = AgentToolExchange(listOf(call), listOf(read))
            val body = (read.content as ToolResultContent.Json).value.jsonObject
            val repeat = call.copy(callId = "saved-result-consume-repeat-$pages")
            assertEquals(repeat.arguments, progress.advanceSavedRead(repeat, definition).arguments)
            val replay = ToolReplayPreparation.prepare(listOf(exchange), 1200, 512, true, "Read both immutable source ranges")
            assertTrue(replay.compactedTokens <= 1200)
            val onWire = replay.exchanges.flatMap { it.results }.single { it.callId == call.callId }
            assertEquals(read.content, onWire.content)
            val acknowledged = ToolResultDeliveryProof.capture(listOf(onWire))
            delivered += exchange
            digests.putAll(acknowledged)
            progress.observeDelivered(delivered, digests)
            for (item in body.getValue("items").jsonArray) {
                val row = item.jsonObject
                val content = collected.getValue(row.getValue("path").jsonPrimitive.content)
                assertEquals(content.length, row.getValue("range_offset").jsonPrimitive.int)
                content.append(row.getValue("content").jsonPrimitive.content)
            }
            pages++
            if (body["local_page_complete"] == JsonPrimitive(true)) break
            val next = body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject
            assertEquals(next, progress.advanceSavedRead(repeat, definition).arguments)
            assertTrue(requireNotNull(GitHubSavedReadProgress.cursor(next)).offset > cursor.offset)
            val snapshot = requireNotNull(views.checkpoint("scope", read)).second
            views = GitHubResultViews().also { assertTrue(it.restore("scope", "github_read", name, next.getValue("view_cursor").jsonPrimitive.content, snapshot)) }
            progress = GitHubReplayRecovery.State(delivered.flatMap { it.calls }, delivered.flatMap { it.results })
            progress.observeDelivered(delivered, digests)
            assertEquals(next, progress.advanceSavedRead(repeat, definition).arguments)
            call = ProviderEvent.ToolCall("saved-result-consume-page-$pages", name, next)
            assertTrue("Traversal must make bounded progress", pages < 80)
        }
        assertEquals(originals, collected.mapValues { it.value.toString() })
    }

    @Test fun sourcePrefixAndMalformedExtentNeverAcknowledgeUnreadCharacters() {
        val views = GitHubResultViews()
        val source = buildJsonObject {
            put("commit_sha", "a".repeat(40))
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Long.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 1)
                            put("content", "val text = \"🍁 original source\"\n".repeat(400))
                        }
                    )
                )
            )
        }
        val original = views.present("scope", "github_read", name, AgentToolResult("initial", ToolResultContent.Json(source), false))
        val native = (original.content as ToolResultContent.Json).value.jsonObject
        val arguments = native.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject
        val call = ProviderEvent.ToolCall("read", name, arguments)
        val read = views.read("scope", "github_read", name, arguments.getValue("view_cursor").jsonPrimitive.content, call.callId)
        val exchange = AgentToolExchange(listOf(call), listOf(read))
        val proposal = call.copy(callId = "saved-result-consume-repeat")
        val projected = read.copy(content = requireNotNull(GitHubReplayRecovery.compact(read.content, 1100)))
        val progress = GitHubSavedReadProgress()
        progress.observe(listOf(exchange), ToolResultDeliveryProof.capture(listOf(projected)))
        assertEquals(proposal, progress.advance(proposal, definition))
        val body = (read.content as ToolResultContent.Json).value.jsonObject
        val altered = read.copy(content = ToolResultContent.Json(JsonObject(body + ("source_view_end" to JsonPrimitive(body.getValue("source_view_end").jsonPrimitive.int + 10)))))
        progress.observe(listOf(exchange.copy(results = listOf(altered))), ToolResultDeliveryProof.capture(listOf(altered)))
        assertEquals(proposal, progress.advance(proposal, definition))
        progress.observe(listOf(exchange), ToolResultDeliveryProof.capture(listOf(read)))
        assertEquals(body.getValue("continuation_call").jsonObject.getValue("arguments"), progress.advance(proposal, definition).arguments)
    }

    @Test fun sourceCompactionRetainsLocatedCharactersBeforeRepeatedEnvelopeMetadata() {
        val source = buildJsonObject {
            put("schema", "github.operation.v1")
            put("operation", "github_read")
            put("source_page", true)
            put("commit_sha", "a".repeat(40))
            put("local_page_complete", false)
            put("metadata", buildJsonObject { put("description", "redundant metadata ".repeat(200)) })
            put("semantic_summary", buildJsonObject { put("description", "redundant summary ".repeat(200)) })
            put(
                "recovery_call",
                buildJsonObject {
                    put("tool", name)
                    put("arguments", buildJsonObject { put("view_cursor", "issued:8388608:1536") })
                }
            )
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Unicode.kt")
                            put("sha", "b".repeat(40))
                            put("start_line", 21)
                            put("end_line", 120)
                            put("range_offset", 100)
                            put("range_end", false)
                            put("content", "val source = \"🍁 café\"\n".repeat(100))
                        }
                    )
                )
            )
        }
        val compacted = requireNotNull(GitHubReplayRecovery.compact(ToolResultContent.Json(source), 1536)) as ToolResultContent.Json
        val body = compacted.value.jsonObject
        assertTrue(body.toString().length <= 1536)
        assertFalse(body.containsKey("metadata"))
        assertFalse(body.containsKey("semantic_summary"))
        assertEquals(source["recovery_call"], body["continuation_call"])
        val row = body.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(21), row["start_line"])
        assertEquals(JsonPrimitive(100), row["range_offset"])
        val characters = row.getValue("content").jsonPrimitive.content
        assertTrue(characters.length > 200)
        assertFalse(characters.last().isHighSurrogate())
        assertEquals(JsonPrimitive(true), body["replay_compacted"])
        assertEquals(JsonPrimitive(false), body["previously_delivered"])
    }
}
