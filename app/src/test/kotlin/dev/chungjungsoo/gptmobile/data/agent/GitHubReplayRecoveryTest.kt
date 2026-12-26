package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReplayRecoveryTest {
    @Test fun sourceHandlesAndVerificationReceiptsHaveDistinctAcceptedFormats() {
        assertTrue(GitHubOperationTool.isIssuedReadHandle("a".repeat(64)))
        assertTrue(GitHubOperationTool.isIssuedReadHandle("ev_" + "b".repeat(24)))
        for (invalid in listOf("E1", "not-an-issued-handle", "a".repeat(63), "ev_" + "b".repeat(23))) {
            assertFalse(GitHubOperationTool.isIssuedReadHandle(invalid))
        }
    }

    @Test fun progressingSavedPagesGrowOnlyWithinIssuedRoundAndOutputCapacity() {
        val views = GitHubResultViews()
        val request = buildJsonObject {
            put("action", "detail")
            put("tag_name", "v1")
        }
        val source = views.present(
            "scope",
            "github_release",
            "github_release",
            AgentToolResult("original", ToolResultContent.Json(buildJsonObject { put("body", "retained ".repeat(4_000)) }), false),
            request
        )
        val history = mutableListOf(
            AgentToolExchange(
                listOf(ProviderEvent.ToolCall("original", "github_release", request)),
                listOf(source.copy(content = requireNotNull(GitHubReplayRecovery.compact(source.content, 1600))))
            )
        )
        val definitions = listOf(GitHubOperationTool.definition("github_release"))
        val first = requireNotNull(GitHubReplayRecovery.nextSavedRead(history, definitions, 512, admittedReplayTokens = 4096))
        assertTrue(first.arguments.getValue("view_cursor").jsonPrimitive.content.endsWith(":1536"))
        val page = views.read("scope", "github_release", "github_release", first.arguments.getValue("view_cursor").jsonPrimitive.content, first.callId)
        assertFalse(page.isError)
        history += AgentToolExchange(listOf(first), listOf(page))
        val next = requireNotNull(GitHubReplayRecovery.nextSavedRead(history, definitions, 512, admittedReplayTokens = 4096))
        val cursor = next.arguments.getValue("view_cursor").jsonPrimitive.content
        assertTrue(cursor.endsWith(":8192"))
        assertTrue(requireNotNull(GitHubSavedReadProgress.cursor(cursor)).offset > 0)
        val bounded = requireNotNull(GitHubReplayRecovery.nextSavedRead(history, definitions, 512, admittedReplayTokens = 4096, maxOutputBytes = 4096))
        assertTrue(bounded.arguments.getValue("view_cursor").jsonPrimitive.content.endsWith(":4096"))
        val narrow = requireNotNull(GitHubReplayRecovery.nextSavedRead(history, definitions, 512, admittedReplayTokens = 1024))
        assertTrue(narrow.arguments.getValue("view_cursor").jsonPrimitive.content.endsWith(":1536"))
        val saved = requireNotNull(views.checkpoint("scope", source)).second
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_release", "github_release", cursor, saved))
        val resumed = restored.read("scope", "github_release", "github_release", cursor, next.callId)
        assertFalse(resumed.isError)
        assertFalse(resumed.dispatched)
        assertTrue(ToolHandoffReceipt.payload(resumed.content).toByteArray().size <= 8192)
    }

    @Test fun controlAndJournalDecorationsCannotReplaceTheCanonicalNativePageDigest() = runTest {
        val views = GitHubResultViews()
        val source = views.present(
            "scope",
            "github_release",
            "github_release",
            AgentToolResult("original", ToolResultContent.Json(buildJsonObject { put("body", "retained ".repeat(600)) }), false),
            buildJsonObject {
                put("action", "detail")
                put("tag_name", "v1")
            }
        )
        val recipe = (source.content as ToolResultContent.Json).value.jsonObject.getValue("recovery_call").jsonObject
        val call = ProviderEvent.ToolCall("saved-result-consume-native", "github_release", recipe.getValue("arguments").jsonObject)
        val page = views.read("scope", "github_release", "github_release", call.arguments.getValue("view_cursor").jsonPrimitive.content, call.callId)
        assertFalse(page.isError)
        val nativeDigest = ToolResultDeliveryProof.digest(page.content)
        assertEquals(JsonPrimitive(nativeDigest), page.executionReceipt?.get("saved_view_body_sha256"))
        val state = GitHubReplayRecovery.State(listOf(call), listOf(page))
        val decorated = page.copy(
            content = ToolResultContent.Json(JsonObject((page.content as ToolResultContent.Json).value.jsonObject + ("agent_instruction" to JsonPrimitive("Preserve the accepted task and continue the pending page.")))),
            executionReceipt = JsonObject(page.executionReceipt.orEmpty() + ("journal_projection_sha256" to JsonPrimitive(nativeDigest)))
        )
        val history = listOf(AgentToolExchange(listOf(call), listOf(decorated)))
        assertEquals(mapOf(call.callId to nativeDigest), state.pendingSavedPageDeliveries(history, emptyMap()))
        assertTrue(state.pendingSavedPageDeliveries(history, mapOf(call.callId to ToolResultDeliveryProof.digest(decorated.content))).isNotEmpty())
        assertTrue(state.pendingSavedPageDeliveries(history, mapOf(call.callId to nativeDigest)).isEmpty())
        val journal = ToolBatchCheckpoint(null, "scope-profile-task")
        journal.enqueue(listOf(call))
        journal.execute(call) { page }
        journal.finish()
        val restored = journal.readingSourceBodies(mapOf(call.callId to call), mapOf(call.callId to nativeDigest))
        assertEquals(page.content, restored[call.callId])
        val compact = page.copy(content = requireNotNull(GitHubReplayRecovery.compact(page.content, 1600)))
        val projected = mutableListOf(AgentToolExchange(listOf(call), listOf(compact)))
        val pending = state.pendingSavedPageDeliveries(projected, emptyMap())
        assertEquals(mapOf(call.callId to nativeDigest), pending)
        assertFalse(state.restoreJournalPage(pending, projected, journal, 512))
        assertFalse(state.restoreJournalPage(mapOf(call.callId to "b".repeat(64)), projected, journal, 8192))
        assertTrue(state.restoreJournalPage(pending, projected, journal, 8192))
        assertEquals(page.content, projected.single().results.single().content)
        assertEquals(pending, state.pendingSavedPageDeliveries(projected, emptyMap()))
        assertTrue(state.pendingSavedPageDeliveries(projected, ToolResultDeliveryProof.capture(projected.single().results)).isEmpty())
        assertFalse(state.restoreJournalPage(pending, projected, journal, 8192))
        val wrongCall = call.copy(arguments = JsonObject(call.arguments + ("tag_name" to JsonPrimitive("another-tag"))))
        assertTrue(journal.readingSourceBodies(mapOf(call.callId to wrongCall), mapOf(call.callId to nativeDigest)).isEmpty())
    }

    @Test fun aRepeatLimitedRefLookupKeepsTheLastUndispatchedBlocker() {
        val call = ProviderEvent.ToolCall(
            "first",
            "github_context",
            buildJsonObject {
                put("action", "resolve")
                put("ref", "main")
            }
        )
        val failure = AgentToolResult(call.callId, ToolResultContent.Text("Lookup unavailable"), true, errorCode = "GITHUB_NOT_CONFIGURED", dispatched = false)
        val history = listOf(AgentToolExchange(listOf(call), listOf(failure)))
        val replay = requireNotNull(GitHubReplayRecovery.repeated(call.copy(callId = "repeat"), history, "Repeat limit"))
        val content = (replay.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("GITHUB_NOT_CONFIGURED"), content["previous_error_code"])
        assertEquals(JsonPrimitive("first"), content["previous_call_id"])
        assertFalse(replay.dispatched)
    }

    @Test fun issuedLargerPagesBatchRecoveryWithinTheActualReplayAllowanceAndSurviveRestart() {
        val views = GitHubResultViews()
        val original = "retained-".repeat(600)
        val request = buildJsonObject {
            put("action", "detail")
            put("tag_name", "v1")
        }
        val source = views.present(
            "scope",
            "github_release",
            "github_release",
            AgentToolResult("original", ToolResultContent.Json(buildJsonObject { put("body", original) }), false),
            request
        )
        val initial = AgentToolExchange(
            listOf(ProviderEvent.ToolCall("original", "github_release", request)),
            listOf(source.copy(content = requireNotNull(GitHubReplayRecovery.compact(source.content, 1600))))
        )
        val definitions = listOf(GitHubOperationTool.definition("github_release"))
        fun selected(tokens: Int) = requireNotNull(GitHubReplayRecovery.nextSavedRead(listOf(initial), definitions, tokens))
        assertTrue(selected(512).arguments["view_cursor"]!!.jsonPrimitive.content.endsWith(":1536"))
        assertTrue(selected(1400).arguments["view_cursor"]!!.jsonPrimitive.content.endsWith(":4096"))
        val large = selected(3000)
        val largeCursor = large.arguments["view_cursor"]!!.jsonPrimitive.content
        assertTrue(largeCursor.endsWith(":8192"))
        val snapshot = requireNotNull(views.checkpoint("scope", source)).second
        assertTrue(snapshot["issued_cursors"]!!.toString().contains(largeCursor))
        val restored = GitHubResultViews()
        assertTrue(restored.restore("scope", "github_release", "github_release", largeCursor, snapshot))
        val afterRestart = restored.read("scope", "github_release", "github_release", largeCursor, large.callId)
        assertFalse(afterRestart.isError)
        assertFalse(afterRestart.dispatched)
        val forged = restored.read("scope", "github_release", "github_release", largeCursor.substringBeforeLast(':') + ":6000", "forged")
        assertEquals("SAVED_VIEW_CURSOR_ALTERED", forged.errorCode)

        fun consume(tokens: Int): Int {
            val history = mutableListOf(initial)
            val pieces = sortedMapOf<Int, String>()
            var pages = 0
            while (true) {
                val call = GitHubReplayRecovery.nextSavedRead(history, definitions, tokens) ?: break
                val cursor = call.arguments["view_cursor"]!!.jsonPrimitive.content
                val page = views.read("scope", "github_release", "github_release", cursor, call.callId)
                assertFalse(page.isError)
                assertTrue(page.content.let { (it as ToolResultContent.Json).value.toString().encodeToByteArray().size } <= tokens * 3)
                history += AgentToolExchange(listOf(call), listOf(page))
                val replay = ToolExchangeCompactor.compact(history, tokens * 8, tokens)
                val delivered = (replay.last().results.last().content as ToolResultContent.Json).value.jsonObject
                assertFalse(delivered.containsKey("replay_compacted"))
                for (record in delivered["fragments"] as JsonArray) {
                    val fragment = record.jsonObject
                    if (fragment["pointer"]?.jsonPrimitive?.content == "/body") {
                        val offset = fragment["offset"]?.jsonPrimitive?.intOrNull ?: 0
                        assertEquals(null, pieces.put(offset, fragment["value"]!!.jsonPrimitive.content))
                    }
                }
                pages++
                assertTrue(pages <= 32)
            }
            assertEquals(original, pieces.values.joinToString(""))
            return pages
        }
        val smallPages = consume(512)
        val largePages = consume(3000)
        assertTrue("Expected fewer local pages: small=$smallPages large=$largePages", largePages < smallPages)
    }

    @Test fun previouslyDeliveredPagesKeepUnreadContinuationInsteadOfRecoveringConsumedBytes() {
        val recovery = buildJsonObject {
            put("tool", "github_read")
            put("arguments", buildJsonObject { put("view_cursor", "saved:0:1536") })
        }
        val page = ToolResultContent.Json(JsonObject((content as ToolResultContent.Json).value.jsonObject + ("recovery_call" to recovery)))
        val compact = (GitHubReplayRecovery.compact(page, 1600, consumed = true) as ToolResultContent.Json).value.jsonObject
        assertEquals(next, compact["continuation_call"])
        assertEquals(JsonPrimitive(true), compact["previously_delivered"])
        assertFalse(compact.containsKey("recovery_required"))
        val unread = (GitHubReplayRecovery.compact(page, 1600) as ToolResultContent.Json).value.jsonObject
        assertEquals(recovery, unread["continuation_call"])
    }

    @Test fun recoveryCursorsKeepTheirScopeOperationAndByteCeiling() = runTest {
        val views = GitHubResultViews()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject) =
                AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("body", "retained ".repeat(400)) }), false)
        }
        val owner = GitHubOperationTool("github_release", backend, "owner", views = views)
        val first = owner.execute("first", buildJsonObject { put("action", "list") })
        val recovery = (first.content as ToolResultContent.Json).value.jsonObject["recovery_call"]!!.jsonObject["arguments"]!!.jsonObject
        val foreign = GitHubOperationTool("github_release", backend, "other-account", views = views).execute("foreign", recovery)
        assertEquals("SAVED_VIEW_UNAVAILABLE", foreign.errorCode)
        assertFalse(foreign.dispatched)
        val wrongOperation = GitHubOperationTool("github_ci", backend, "owner", views = views).execute("wrong-operation", recovery)
        assertEquals("SAVED_VIEW_WRONG_OPERATION", wrongOperation.errorCode)
        assertFalse(wrongOperation.dispatched)
        val correction = (wrongOperation.content as ToolResultContent.Json).value.jsonObject["correction_call"]!!.jsonObject
        assertEquals(JsonPrimitive("github_release"), correction["tool"])
        assertEquals(recovery["view_cursor"], correction["arguments"]!!.jsonObject["view_cursor"])
        val cursor = recovery["view_cursor"]!!.jsonPrimitive.content.substringBeforeLast(':')
        for (suffix in listOf(":0", ":999999", ":1536:extra")) {
            val result = owner.execute("invalid-$suffix", buildJsonObject { put("view_cursor", cursor + suffix) })
            assertEquals("SAVED_VIEW_UNAVAILABLE", result.errorCode)
            assertFalse(result.dispatched)
        }
        assertFalse(owner.execute("authorized", recovery).isError)
    }

    @Test fun aCompactedMutationReceiptIsReadWithoutRepeatingTheMutation() = runTest {
        var mutations = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                mutations++
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("sha", "b".repeat(40))
                            put("details", "Accepted commit details ".repeat(600))
                        }
                    ),
                    false
                )
            }
        }
        val tool = GitHubOperationTool("github_commit", backend, "receipt-recovery", views = GitHubResultViews())
        val input = buildJsonObject {
            put("action", "commit")
            put("stage_id", "stage")
            put("branch", "work")
            put("expected_head_sha", "a".repeat(40))
            put("message", "Apply staged fix")
        }
        val first = tool.execute("commit", input)
        val compact = (GitHubReplayRecovery.compact(first.content, 1536) as ToolResultContent.Json).value.jsonObject
        val saved = compact["continuation_call"]!!.jsonObject["arguments"]!!.jsonObject
        assertTrue(GitHubAuthorizationBoundary.isReplayableRead("github_commit", saved))
        val recovered = tool.execute("inspect-receipt", saved)
        assertFalse(recovered.isError)
        assertFalse(recovered.dispatched)
        assertEquals(1, mutations)
    }

    @Test fun aCompactedFreshPageIsRecoveredFromItsStartWithoutAnotherBackendCall() = runTest {
        val original = (0..199).joinToString("\n") { "$it:hé🙂" }
        var backendCalls = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                backendCalls++
                return AgentToolResult(callId, ToolResultContent.Json(buildJsonObject { put("body", original) }), false)
            }
        }
        val tool = GitHubOperationTool("github_release", backend, "recover-current-page", views = GitHubResultViews())
        // List results intentionally preview long notes. A selected release's
        // detail retains the full body and exercises actual replay compaction.
        val input = buildJsonObject {
            put("action", "detail")
            put("tag_name", "v1")
        }
        val first = tool.execute("original", input)
        assertTrue((first.content as ToolResultContent.Json).value.jsonObject.containsKey("data"))
        val initialCall = ProviderEvent.ToolCall("original", "github_release", input)
        val firstReplay = ToolExchangeCompactor.compact(listOf(AgentToolExchange(listOf(initialCall), listOf(first))), 1000, 512)
        val compact = (firstReplay.single().results.single().content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), compact["recovery_required"])
        assertEquals(JsonPrimitive(false), compact["local_page_complete"])
        assertFalse(compact.containsKey("remote_continuations"))
        var next = compact["continuation_call"]!!.jsonObject["arguments"]!!.jsonObject
        assertTrue(next["view_cursor"]!!.jsonPrimitive.content.contains(":0:"))
        val pieces = sortedMapOf<Int, String>()
        val history = (0..79).map { index ->
            val call = ProviderEvent.ToolCall("old-$index", "github_read", buildJsonObject { put("evidence_id", "old-evidence-$index") })
            AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("Earlier result"), false)))
        }.toMutableList()
        var pages = 0
        while (true) {
            assertTrue(GitHubAuthorizationBoundary.isReplayableRead("github_release", next))
            val call = ProviderEvent.ToolCall("recover-${pages++}", "github_release", next)
            val recovered = tool.execute(call.callId, call.arguments)
            assertFalse(recovered.isError)
            assertFalse(recovered.dispatched)
            history += AgentToolExchange(listOf(call), listOf(recovered))
            val replay = ToolExchangeCompactor.compact(history, 4000, 512)
            assertTrue(ToolExchangeCompactor.estimateTokens(replay) <= 4000)
            val delivered = (replay.last().results.last().content as ToolResultContent.Json).value.jsonObject
            assertFalse(delivered.containsKey("replay_compacted"))
            for (row in delivered["fragments"] as JsonArray) {
                val fragment = row.jsonObject
                if (fragment["pointer"]?.jsonPrimitive?.content == "/body") {
                    val offset = fragment["offset"]?.jsonPrimitive?.intOrNull ?: 0
                    assertEquals(null, pieces.put(offset, fragment["value"]!!.jsonPrimitive.content))
                }
            }
            val continuation = delivered["continuation_call"] as? JsonObject ?: break
            next = continuation["arguments"]!!.jsonObject
            assertTrue(pages < 80)
        }
        assertEquals(original, pieces.values.joinToString(""))
        assertEquals(1, backendCalls)
    }

    private val next = buildJsonObject {
        put("tool", "github_read__github_api")
        put("arguments", buildJsonObject { put("view_cursor", "saved-result:42") })
    }
    private val content = ToolResultContent.Json(
        buildJsonObject {
            put("schema", "github.operation.v1")
            put("operation", "github_read")
            put("data", "source code ".repeat(2000))
            put("continuation_call", next)
        }
    )

    @Test fun replayCompactionPreservesTheExactContinuationAsValidJson() {
        val call = ProviderEvent.ToolCall("read", "github_read__github_api", buildJsonObject { put("path", "A.kt") })
        val result = AgentToolResult(call.callId, content, false)
        val replay = ToolExchangeCompactor.compact(listOf(AgentToolExchange(listOf(call), listOf(result))), 1000, 256)
        val compact = (replay.single().results.single().content as ToolResultContent.Json).value as JsonObject
        assertEquals(next, compact["continuation_call"])
        assertTrue(ToolExchangeCompactor.estimateTokens(replay) <= 1000)
    }

    @Test fun suppressionReturnsThePriorContinuationWithoutRepeatingTheRead() {
        val call = ProviderEvent.ToolCall("original", "github_read__github_api", buildJsonObject { put("path", "A.kt") })
        val exchanges = listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, content, false))))
        val recovered = requireNotNull(GitHubReplayRecovery.repeated(call.copy(callId = "repeat"), exchanges, "Repeat limit"))
        assertFalse(recovered.dispatched)
        assertFalse(recovered.isError)
        assertTrue(recovered.sharedResult)
        assertEquals(null, recovered.errorCode)
        assertEquals(next, (recovered.content as ToolResultContent.Json).value.let { it as JsonObject }["continuation_call"])
        assertEquals(null, GitHubReplayRecovery.repeated(call.copy(arguments = buildJsonObject { put("path", "B.kt") }), exchanges, "Repeat limit"))
    }

    @Test fun rejectedReadIdentifiesThePriorRequestAndPreservesAnUncertainOutcome() {
        val call = ProviderEvent.ToolCall(
            "earlier",
            "github_context__github_api",
            buildJsonObject {
                put("action", "resolve")
                put("ref", "main")
            }
        )
        fun repeatAfter(error: String) = GitHubReplayRecovery.repeated(
            call.copy(callId = "again"),
            listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, ToolResultContent.Text("blocked"), true, errorCode = error, dispatched = false)))),
            "Repeat limit"
        )
        val rejected = requireNotNull(repeatAfter("NOT_DISPATCHED"))
        assertEquals("NOT_DISPATCHED", rejected.errorCode)
        assertFalse(rejected.dispatched)
        val evidence = (rejected.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("earlier"), evidence["previous_call_id"])
        assertEquals(JsonPrimitive(1), evidence["prior_attempt_count"])
        assertEquals(null, repeatAfter("DISPATCH_OUTCOME_UNKNOWN"))
    }

    @Test fun repeatedSuppressionKeepsTheOriginalReferenceAndDoesNotNestWrappers() {
        val call = ProviderEvent.ToolCall("original", "github_read__github_api", buildJsonObject { put("path", "A.kt") })
        val original = AgentToolResult(call.callId, content, false)
        val history = mutableListOf(AgentToolExchange(listOf(call), listOf(original)))
        var initialSize = 0
        repeat(8) { index ->
            val repeatedCall = call.copy(callId = "repeat-$index")
            val result = requireNotNull(GitHubReplayRecovery.repeated(repeatedCall, history, "Repeat limit"))
            val body = (result.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive("original"), body["previous_call_id"])
            assertEquals(next, body["continuation_call"])
            assertFalse(body.getValue("retained_result_preview").toString().contains("github.repeat.v1"))
            if (index == 0) initialSize = body.toString().length
            assertEquals(initialSize, body.toString().length)
            assertFalse(result.dispatched)
            history += AgentToolExchange(listOf(repeatedCall), listOf(result))
        }
    }

    @Test fun aSuppressionStillPointsAtItsSourceAfterTheOriginalLeavesReplay() {
        val call = ProviderEvent.ToolCall("original", "github_read__github_api", buildJsonObject { put("path", "A.kt") })
        val firstCall = call.copy(callId = "repeat-one")
        val first = requireNotNull(GitHubReplayRecovery.repeated(firstCall, listOf(AgentToolExchange(listOf(call), listOf(AgentToolResult(call.callId, content, false)))), "Repeat limit"))
        val second = requireNotNull(GitHubReplayRecovery.repeated(call.copy(callId = "repeat-two"), listOf(AgentToolExchange(listOf(firstCall), listOf(first))), "Repeat limit"))
        val prior = (first.content as ToolResultContent.Json).value.jsonObject
        val current = (second.content as ToolResultContent.Json).value.jsonObject
        assertEquals(prior, current)
        assertEquals(JsonPrimitive("original"), current["previous_call_id"])
        assertFalse(second.dispatched)
    }

    @Test fun olderStructuredErrorsKeepExecutableCorrectionsIntact() {
        val error = ToolResultContent.Json(
            buildJsonObject {
                put("schema", "github.arguments.v1")
                put("message", "Wrong fields. ".repeat(80))
                put("correction_call", next)
            }
        )
        val call = ProviderEvent.ToolCall("old", "github_read", buildJsonObject {})
        val pair = AgentToolExchange(listOf(call), listOf(AgentToolResult("old", error, true)))
        val later = AgentToolExchange(listOf(call.copy(callId = "new")), listOf(AgentToolResult("new", ToolResultContent.Text("ok"), false)))
        val replay = ToolExchangeCompactor.compact(listOf(pair, later), 4000, 512)
        val retained = (replay.first().results.single().content as ToolResultContent.Json).value as JsonObject
        assertEquals(next, retained["correction_call"])
    }
}
