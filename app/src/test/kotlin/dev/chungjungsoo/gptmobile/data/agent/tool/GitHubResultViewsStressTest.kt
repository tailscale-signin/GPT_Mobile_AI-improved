package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AcceptedIntelligenceEffortScope
import dev.chungjungsoo.gptmobile.data.agent.AgentRunLimits
import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolExecutionBudget
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubPinnedPathResolver
import dev.chungjungsoo.gptmobile.data.github.GitHubReadValidation
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.github.GitHubReviewSourceHints
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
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

class GitHubResultViewsStressTest {
    @Test fun unresolvedReadIsNotReissuedAsSourceEvidenceOrSavedPageReplay() {
        val head = "a".repeat(40)
        val query = Json.parseToJsonElement("""{"tool":"github_search__selected","arguments":{"owner":"o","repo":"r","commit_sha":"$head","mode":"paths","query":"Missing.kt"}}""").jsonObject
        val request = Json.parseToJsonElement("""{"owner":"o","repo":"r","commit_sha":"$head","ranges":[{"path":"src/Missing.kt"}]}""").jsonObject
        val failure = buildJsonObject {
            put("schema", "github.read_validation.v1")
            put("status", "PRECHECK_REJECTED")
            put("read_dispatched", false)
            put("retry_unchanged", false)
            put("error_code", "GITHUB_TREE_INCOMPLETE")
            put("commit_sha", head)
            put("corrective_actions", kotlinx.serialization.json.JsonArray(listOf(query)))
        }
        val result = AgentToolResult("rejected", ToolResultContent.Json(failure), true, errorCode = "GITHUB_TREE_INCOMPLETE", dispatched = false)
        val views = GitHubResultViews(pageBytes = 2048)
        val shown = views.present("scope", "github_read", "github_read__selected", result, request)
        assertTrue(shown.isError)
        assertFalse(shown.dispatched)
        val body = data(shown)
        assertEquals(failure, body["data"])
        assertFalse("source_recovery_call" in body)
        assertFalse("recovery_call" in body)
        assertFalse("recovery_options" in body)
        assertFalse(body["saved_query_available"] == JsonPrimitive(true))
    }

    @Test fun ciSourcePrecheckKeepsThePinnedCorrectionInEveryEffortMode() = runTest {
        val head = "a".repeat(40)
        val log = buildJsonObject { put("excerpt", "Uploaded artifacts/status.json. See config/build.json:42") }
        val source = GitHubReviewSourceHints.exactSourceLocations(log, ciObservation = true).single()
        val request = buildJsonObject {
            put("commit_sha", head)
            put("ranges", JsonArray(listOf(source)))
        }
        for (githubTask in listOf(false, true)) {
            for (effort in IntelligenceEffort.entries + null) {
                withContext(AcceptedIntelligenceEffortScope(effort)) {
                    val scope = "precheck-${effort?.name ?: "legacy"}-${if (githubTask) "verified" else "ordinary"}"
                    var prechecks = 0
                    val backend = object : AgentTool {
                        override val definition = AgentToolDefinition("github", "Pinned tree", buildJsonObject {})
                        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                            prechecks++
                            assertEquals(JsonPrimitive("read_ranges"), arguments["action"])
                            val path = arguments.getValue("ranges").jsonArray.single().jsonObject.getValue("path").jsonPrimitive.content
                            assertEquals("config/build.json", path)
                            return try {
                                GitHubPinnedPathResolver.resolve(path, emptyMap(), head, treeComplete = false)
                                error("No file was observed")
                            } catch (failure: GitHubReadValidation) {
                                AgentToolResult(callId, ToolResultContent.Json(failure.details), true, errorCode = failure.code, dispatched = false)
                            }
                        }
                    }
                    val views = GitHubResultViews(pageBytes = (effort?.budget?.output ?: 8192).coerceAtLeast(2048))
                    val read = GitHubOperationTool("github_read", backend, scope, "github_read__selected", views)
                    val limits = AgentRunLimits(
                        maxToolCalls = effort?.ordinaryToolCalls ?: AgentRunLimits.DEFAULT_MAX_TOOL_CALLS,
                        contextTokens = effort?.budget?.context ?: Int.MAX_VALUE,
                        githubTask = githubTask,
                        githubTaskRequest = "Review the source referenced by this CI failure".takeIf { githubTask },
                        githubMode = true
                    )
                    val budget = ToolExecutionBudget(limits)
                    if (githubTask) budget.updateVerificationBudget(pendingCriteria = 1, cleanupReserve = 0)
                    val result = budget.bind(read).execute(scope, request)
                    assertEquals(scope, 1, budget.usedCalls())
                    assertEquals(scope, 1, prechecks)
                    assertEquals(scope, "GITHUB_TREE_INCOMPLETE", result.errorCode)
                    assertFalse(result.dispatched)
                    val page = data(result)
                    assertFalse("source_recovery_call" in page || "recovery_call" in page)
                    val failure = page.getValue("data").jsonObject
                    assertEquals(JsonPrimitive(false), failure["retry_unchanged"])
                    val correction = failure.getValue("corrective_actions").jsonArray.first().jsonObject
                    assertEquals(JsonPrimitive("github_search__selected"), correction["tool"])
                    val arguments = correction.getValue("arguments").jsonObject
                    assertEquals(JsonPrimitive(head), arguments["commit_sha"])
                    assertEquals(JsonPrimitive("build.json"), arguments["query"])
                    assertTrue(ToolArgumentValidator.errors(arguments, GitHubOperationTool.definition("github_search").inputSchema).isEmpty())
                }
            }
        }
    }

    @Test fun overflowingCompactCommitPageNeverExpandsBackIntoRawSignatures() {
        val views = GitHubResultViews(pageBytes = 2048)
        fun rows(raw: Boolean) = kotlinx.serialization.json.JsonArray(
            (1..30).map { index ->
                buildJsonObject {
                    put("sha", index.toString(16).padStart(40, 'a'))
                    put(
                        "commit",
                        buildJsonObject {
                            put(if (raw) "message" else "subject", "Commit $index " + "useful subject ".repeat(6))
                            if (raw) put("verification", buildJsonObject { put("signature", "RAW_SIGNATURE_".repeat(400)) })
                        }
                    )
                }
            }
        )
        val original = buildJsonObject { put("items", rows(true)) }
        val compact = buildJsonObject { put("items", rows(false)) }
        val source = AgentToolResult("commits", ToolResultContent.Json(compact), false, retainedContent = ToolResultContent.Json(original))
        val shown = views.present("scope", "github_context", "github_context", source, buildJsonObject { put("action", "commits") })
        assertEquals(source.retainedContent, shown.retainedContent)
        var page = data(shown)
        var pages = 0
        val delivered = StringBuilder()
        while (true) {
            assertEquals(JsonPrimitive("COMPACT"), page["projection"])
            assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(original.toString())), page["source_sha256"])
            assertFalse(page.toString().contains("RAW_SIGNATURE_"))
            delivered.append(page["fragments"])
            assertTrue(++pages < 100)
            if (page["local_page_complete"] == JsonPrimitive(true)) break
            page = data(views.read("scope", "github_context", "github_context", cursor(page), "next-$pages"))
        }
        assertTrue(delivered.contains("Commit 30"))
    }

    @Test fun compressedCompactOverflowRestoresWithSeparatePayloadAndOriginalEvidenceHashes() {
        fun records(raw: Boolean) = kotlinx.serialization.json.JsonArray(
            (1..30).map { index ->
                buildJsonObject {
                    put("sha", index.toString(16).padStart(40, 'a'))
                    put("subject", "Commit $index " + "retained subject ".repeat(8))
                    if (raw) put("signature", "RAW_SIGNATURE_".repeat(4000))
                }
            }
        )
        val original = buildJsonObject { put("items", records(true)) }
        val compact = buildJsonObject { put("items", records(false)) }
        val views = GitHubResultViews(pageBytes = 2048)
        val source = AgentToolResult("source", ToolResultContent.Json(compact), false, retainedContent = ToolResultContent.Json(original))
        val first = views.present("scope", "github_context", "github_context", source, buildJsonObject { put("action", "commits") })
        assertEquals(JsonPrimitive("GZIP_JSON_UTF8"), first.executionReceipt?.get("saved_result_encoding"))
        assertEquals(source.retainedContent, first.retainedContent)
        val snapshot = requireNotNull(views.checkpoint("scope", first)).second
        val originalHash = JsonPrimitive(GitHubRepositoryStateStore.digest(original.toString()))
        assertEquals(originalHash, snapshot["source_sha256"])
        assertTrue(snapshot["payload_sha256"] != originalHash)
        val next = cursor(data(first))
        val restored = GitHubResultViews(pageBytes = 2048)
        assertFalse(restored.restore("scope", "github_context", "github_context", next, JsonObject(snapshot + ("payload_sha256" to JsonPrimitive("0".repeat(64))))))
        assertFalse(restored.restore("scope", "github_context", "github_context", next, JsonObject(snapshot + ("compact_projection" to JsonPrimitive(false)))))
        assertTrue(restored.restore("scope", "github_context", "github_context", next, snapshot))
        var page = data(first)
        var pages = 0
        val delivered = StringBuilder()
        while (true) {
            assertEquals(JsonPrimitive("COMPACT"), page["projection"])
            assertEquals(originalHash, page["source_sha256"])
            assertFalse(page.toString().contains("RAW_SIGNATURE_"))
            delivered.append(page["fragments"])
            assertTrue(++pages < 100)
            if (page["local_page_complete"] == JsonPrimitive(true)) break
            page = data(restored.read("scope", "github_context", "github_context", cursor(page), "next-$pages"))
        }
        assertTrue(delivered.contains("Commit 30"))
    }

    @Test fun compressedTextPagesAndRestoredCursorPreserveExactUnicodeOffsets() {
        val original = JsonPrimitive("x".repeat(46) + "🚀" + "界".repeat(360_000))
        val serialized = original.toString()
        val hash = GitHubRepositoryStateStore.digest(serialized)
        val views = GitHubResultViews(pageBytes = 4096)
        val result = views.present("scope", "github_context", "github_context", AgentToolResult("source", ToolResultContent.Json(original), false))
        assertEquals(JsonPrimitive("GZIP_JSON_UTF8"), result.executionReceipt?.get("saved_result_encoding"))
        val first = data(result)
        val next = cursor(first)
        val snapshot = requireNotNull(views.checkpoint("scope", result)).second
        val restored = GitHubResultViews(pageBytes = 4096)
        assertTrue(restored.restore("scope", "github_context", "github_context", next, snapshot))
        val reopened = restored.read("scope", "github_context", "github_context", next, "next")
        assertFalse(reopened.isError)
        assertFalse(reopened.dispatched)
        var end = 0
        for (page in listOf(first, data(reopened))) {
            assertTrue(page.toString().encodeToByteArray().size <= 4096)
            assertEquals(JsonPrimitive(hash), page["source_sha256"])
            for (raw in page.getValue("fragments").jsonArray) {
                val row = raw.jsonObject
                val value = row.getValue("value").jsonPrimitive.content
                assertEquals(JsonPrimitive("json_text"), row["kind"])
                assertEquals(JsonPrimitive(end), row["offset"])
                assertEquals(JsonPrimitive(serialized.length), row["total_characters"])
                assertEquals(serialized.substring(end, end + value.length), value)
                assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(value)), row["sha256"])
                end += value.length
            }
        }
        assertTrue(end > 96)
    }

    @Test fun savedSearchWithALongConnectionNameStillAdvancesWithinTheRequestedBudget() {
        val views = GitHubResultViews(pageBytes = 2048)
        val model = "github_search__" + "connection".repeat(18)
        val raw = AgentToolResult("source", ToolResultContent.Json(JsonPrimitive("value ".repeat(1000))), false)
        var page = data(views.present("scope", "github_search", model, raw))
        var offset = 0
        repeat(200) {
            assertFalse(page.containsKey("page_capacity_exceeded"))
            assertTrue(page.toString().encodeToByteArray().size <= 2048)
            assertEquals(offset, page.getValue("fragment_offset").jsonPrimitive.int)
            val records = page.getValue("fragments").jsonArray
            assertTrue(records.isNotEmpty())
            val end = page.getValue("fragment_end").jsonPrimitive.int
            assertTrue(end > offset)
            offset = end
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) {
                assertEquals(page.getValue("total_fragments").jsonPrimitive.int, offset)
                return
            }
            val cursor = page.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
            page = data(views.read("scope", "github_search", model, cursor, "next"))
        }
        throw AssertionError("The saved search did not finish")
    }

    @Test fun completeSourceAndRemoteRecipesAreRetainedOutsideTheDisplayPage() {
        val views = GitHubResultViews(pageBytes = 2048)
        val source = buildJsonObject {
            put("content", "large original source ".repeat(1000))
            put("continuation", Json.parseToJsonElement("""{"action":"list_branches","page":2}"""))
        }
        val raw = AgentToolResult("read", ToolResultContent.Json(source), false)
        val shown = views.present("scope", "github_context", "github_context__one", raw, Json.parseToJsonElement("""{"action":"branches"}""").jsonObject)
        assertEquals(raw.content, shown.retainedContent)
        assertEquals(JsonPrimitive(true), shown.executionReceipt?.get("retained_original_complete"))
        val recipe = shown.executionReceipt!!.getValue("retained_remote_continuations").jsonArray.single().jsonObject.getValue("call").jsonObject
        assertEquals(JsonPrimitive("github_context__one"), recipe["tool"])
        assertEquals(JsonPrimitive(2), recipe.getValue("arguments").jsonObject["page"])
        assertTrue(data(shown).toString().encodeToByteArray().size <= 2048)
        assertFalse(data(shown).containsKey("retained_remote_continuations"))
    }

    @Test fun alteredRecoveryCursorGetsExactIssuedCorrectionWithoutGrantingAnUnissuedOffset() {
        val views = GitHubResultViews(pageBytes = 2048)
        val first = data(views.present("scope", "github_read", "github_read", AgentToolResult("first", ToolResultContent.Json(JsonPrimitive("source")), false)))
        val issued = first.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        val altered = issued.substringBeforeLast(':')
        val refused = views.read("scope", "github_read", "github_read", altered, "altered")
        assertEquals("SAVED_VIEW_CURSOR_ALTERED", refused.errorCode)
        assertEquals(JsonPrimitive(issued), data(refused).getValue("correction_call").jsonObject.getValue("arguments").jsonObject["view_cursor"])
        assertFalse(refused.dispatched)
        assertEquals("SAVED_VIEW_UNAVAILABLE", views.read("other", "github_read", "github_read", altered, "foreign").errorCode)
        assertEquals("SAVED_VIEW_UNAVAILABLE", views.read("scope", "github_read", "github_read", issued.substringBefore(':') + ":999", "guessed").errorCode)
    }

    @Test fun expiredImmutableViewsExposeExactRecoveryOnlyToTheirAuthorizedScope() {
        var clock = 0L
        val views = GitHubResultViews(now = { clock })
        val request = Json.parseToJsonElement("""{"owner":"o","repo":"r","ranges":[{"path":"A.kt","start_line":1,"end_line":10}]}""").jsonObject
        val sha = "a".repeat(40)
        val raw = AgentToolResult(
            "read",
            ToolResultContent.Json(
                buildJsonObject {
                    put("commit_sha", sha)
                    put("content", "exact source")
                }
            ),
            false
        )
        val first = data(views.present("scope", "github_read", "github_read__connection", raw, request))
        val recipe = first.getValue("source_recovery_call").jsonObject
        assertEquals(JsonObject(request + ("commit_sha" to JsonPrimitive(sha))), recipe.getValue("arguments"))
        val issued = first.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        clock = 600_001
        val expired = data(views.read("scope", "github_read", "github_read__connection", issued, "expired"))
        assertEquals(JsonPrimitive("EXPIRED"), expired["reason"])
        assertEquals(recipe, expired["recovery_call"])
        assertEquals(recipe, expired["source_recovery_call"])
        val identity = expired.getValue("recovery_identity").jsonObject
        assertEquals(JsonPrimitive("github.saved-view-recovery.v1"), identity["schema"])
        assertEquals(JsonPrimitive(issued.substringBefore(':')), identity["view_id"])
        assertEquals(JsonPrimitive(issued), identity["view_cursor"])
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest(issued)), identity["cursor_sha256"])
        assertEquals(JsonPrimitive(GitHubRepositoryStateStore.digest("scope")), identity["scope_sha256"])
        assertEquals(JsonPrimitive("github_read"), identity["operation"])
        assertEquals(JsonPrimitive("github_read__connection"), identity["model_tool"])
        assertEquals(JsonPrimitive("github_read"), identity["original_operation"])
        assertEquals(JsonPrimitive("github_read"), identity["requested_operation"])
        assertEquals(JsonPrimitive("github_read__connection"), identity["original_model_tool"])
        assertEquals(JsonPrimitive("github_read__connection"), identity["requested_model_tool"])
        assertEquals(JsonPrimitive(true), identity["source_recovery_available"])
        assertEquals(JsonPrimitive(false), identity["mutation_replay_allowed"])
        assertEquals(
            Json.parseToJsonElement("""{"tool":"github_context__connection","arguments":{"action":"recovery","owner":"o","repo":"r"}}"""),
            expired["scoped_recovery_call"]
        )
        val expiredWrongOperation = data(views.read("scope", "github_pr", "github_pr__connection", issued, "expired-wrong-operation"))
        val expiredWrongIdentity = expiredWrongOperation.getValue("recovery_identity").jsonObject
        assertEquals(JsonPrimitive(issued), expiredWrongIdentity["view_cursor"])
        assertEquals(JsonPrimitive("github_read"), expiredWrongIdentity["original_operation"])
        assertEquals(JsonPrimitive("github_pr"), expiredWrongIdentity["requested_operation"])
        val foreign = data(views.read("other", "github_read", "github_read__connection", issued, "foreign"))
        assertEquals(JsonPrimitive("UNAVAILABLE_IN_AUTHORIZED_SCOPE"), foreign["reason"])
        assertFalse(foreign.containsKey("recovery_call"))
        assertFalse(foreign.containsKey("recovery_identity"))
        assertFalse(foreign.containsKey("scoped_recovery_call"))
        val mutation = data(views.present("scope", "github_commit", "github_commit", raw, request))
        assertFalse(mutation.containsKey("source_recovery_call"))
    }

    @Test fun wrongOperationReturnsTheFullIssuedIdentityAndOriginatingRoute() {
        val views = GitHubResultViews(pageBytes = 2048)
        val raw = AgentToolResult("raw", ToolResultContent.Json(JsonPrimitive("saved ".repeat(1000))), false)
        val request = Json.parseToJsonElement("""{"owner":"o","repo":"r","evidence_id":"source"}""").jsonObject
        val first = data(views.present("scope", "github_read", "github_read__connection", raw, request))
        val issued = first.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content

        val rejected = data(views.read("scope", "github_pr", "github_pr__connection", issued, "wrong-operation"))

        assertEquals(JsonPrimitive("WRONG_OPERATION"), rejected["reason"])
        assertEquals(
            Json.parseToJsonElement("""{"tool":"github_read__connection","arguments":{"view_cursor":"$issued"}}"""),
            rejected["correction_call"]
        )
        val identity = rejected.getValue("recovery_identity").jsonObject
        assertEquals(JsonPrimitive(issued.substringBefore(':')), identity["view_id"])
        assertEquals(JsonPrimitive(issued), identity["view_cursor"])
        assertEquals(JsonPrimitive("github_read"), identity["original_operation"])
        assertEquals(JsonPrimitive("github_pr"), identity["requested_operation"])
        assertEquals(JsonPrimitive("github_read__connection"), identity["original_model_tool"])
        assertEquals(JsonPrimitive("github_pr__connection"), identity["requested_model_tool"])
        assertEquals(JsonPrimitive(false), identity["mutation_replay_allowed"])
    }
    private fun data(result: AgentToolResult) = (result.content as ToolResultContent.Json).value.jsonObject
    private fun cursor(page: JsonObject) = page["continuation_call"]!!.jsonObject["arguments"]!!.jsonObject["view_cursor"]!!.jsonPrimitive.content

    @Test fun wrongOperationProvidesExactCorrectionOnlyInsideAuthorizedScope() {
        val views = GitHubResultViews(pageBytes = 2048)
        val raw = AgentToolResult("first", ToolResultContent.Json(JsonPrimitive("results ".repeat(1000))), false)
        val first = data(views.present("scope", "github_ci", "github_ci__account", raw))
        val issued = cursor(first)
        val wrong = views.read("scope", "github_read", "github_read__account", issued, "wrong")
        assertEquals("SAVED_VIEW_WRONG_OPERATION", wrong.errorCode)
        assertFalse(wrong.dispatched)
        val correction = data(wrong)["correction_call"]!!.jsonObject
        assertEquals(JsonPrimitive("github_ci__account"), correction["tool"])
        assertEquals(JsonPrimitive(issued), correction["arguments"]!!.jsonObject["view_cursor"])
        assertFalse(views.read("scope", "github_ci", "github_ci__account", issued, "corrected").isError)
        val foreign = views.read("different-scope", "github_read", "github_read__account", issued, "foreign")
        assertEquals("SAVED_VIEW_UNAVAILABLE", foreign.errorCode)
        assertFalse(foreign.content.toString().contains("correction_call"))
    }

    @Test fun everySavedErrorPageKeepsItsFailureClassificationWithoutRedispatch() {
        val views = GitHubResultViews(pageBytes = 2048)
        val raw = AgentToolResult("first", ToolResultContent.Json(JsonPrimitive("failure ".repeat(1000))), true, errorCode = "GITHUB_WRITE_BLOCKED")
        var current = views.present("scope", "github_read", "github_read", raw)
        var count = 0
        while (true) {
            assertTrue(current.isError)
            assertEquals("GITHUB_WRITE_BLOCKED", current.errorCode)
            if (count > 0) assertFalse(current.dispatched)
            val page = data(current)
            assertTrue(page.toString().toByteArray().size <= 2048)
            if (page["local_page_complete"]!!.jsonPrimitive.boolean) break
            current = views.read("scope", "github_read", "github_read", cursor(page), "next")
            assertTrue(++count < 100)
        }
        assertTrue(count > 1)
    }

    @Test fun multibyteTextReconstructsExactlyAcrossEveryUtf16Offset() {
        val views = GitHubResultViews(pageBytes = 2048)
        val source = "quoted \"line\"\n🍁漢字".repeat(200)
        val raw = AgentToolResult("first", ToolResultContent.Json(buildJsonObject { put("text", source) }), false)
        var page = data(views.present("scope", "github_read", "github_read", raw))
        val recovered = StringBuilder()
        var count = 0
        while (true) {
            assertTrue(page.toString().toByteArray().size <= 2048)
            for (fragment in page["fragments"]!!.jsonArray) {
                val row = fragment.jsonObject
                assertEquals("/text", row["pointer"]!!.jsonPrimitive.content)
                assertEquals(recovered.length, row["offset"]!!.jsonPrimitive.int)
                recovered.append(row["value"]!!.jsonPrimitive.content)
            }
            if (page["local_page_complete"]!!.jsonPrimitive.boolean) break
            page = data(views.read("scope", "github_read", "github_read", cursor(page), "next"))
            assertTrue(++count < 100)
        }
        assertEquals(source, recovered.toString())
    }

    @Test fun largeNumericScalarKeepsItsJsonTypeWhenReplayingASavedView() {
        val views = GitHubResultViews(pageBytes = 2048)
        val number = Json.parseToJsonElement("1".repeat(200))
        val raw = AgentToolResult("first", ToolResultContent.Json(number), false)
        val first = data(views.present("scope", "github_read", "github_read", raw))
        val recovery = first["recovery_call"]!!.jsonObject["arguments"]!!.jsonObject["view_cursor"]!!.jsonPrimitive.content
        val replay = data(views.read("scope", "github_read", "github_read", recovery, "replay"))
        val recovered = replay["fragments"]!!.jsonArray.single().jsonObject["value"]!!.jsonPrimitive
        assertFalse(recovered.isString)
        assertEquals(number, recovered)
    }

    @Test fun continuationPointersEscapeSlashAndTildeLikeDataPointers() {
        val views = GitHubResultViews()
        val raw = AgentToolResult(
            "first",
            ToolResultContent.Json(
                buildJsonObject {
                    put(
                        "/~_continuation",
                        buildJsonObject {
                            put("action", "list_commits")
                            put("page", 2)
                        }
                    )
                }
            ),
            false
        )
        val page = data(views.present("scope", "github_context", "github_context", raw))
        assertEquals("/~1~0_continuation", page["remote_continuations"]!!.jsonArray.single().jsonObject["pointer"]!!.jsonPrimitive.content)
    }

    @Test fun capacityRecoveryNarrowsTheSameImmutableFileOffsetAndDoesNotLoop() {
        val views = GitHubResultViews(capacityBytes = 100)
        val raw = AgentToolResult(
            "first",
            ToolResultContent.Json(
                buildJsonObject {
                    put("sha", "a".repeat(40))
                    put("data", "x".repeat(4000))
                }
            ),
            false
        )
        val request = buildJsonObject {
            put("action", "commit")
            put("page", 2)
            put("per_page", 30)
        }
        val first = data(views.present("scope", "github_context", "github_context", raw, request))
        val call = first["recovery_call"]!!.jsonObject["arguments"]!!.jsonObject
        assertEquals(JsonPrimitive(31), call["page"])
        assertEquals(JsonPrimitive(1), call["per_page"])
        assertEquals(JsonPrimitive(false), call["include_patches"])
        assertEquals(JsonPrimitive("a".repeat(40)), call["commit_sha"])
        assertEquals(emptyList<String>(), ToolArgumentValidator.errors(call, GitHubOperationTool.definition("github_context").inputSchema))
        val stillTooLarge = data(views.present("scope", "github_context", "github_context", raw, call))
        assertFalse("recovery_call" in stillTooLarge)
    }

    @Test fun smallSavedPagesCanFinishWithALongRouteAndKeepTheUpstreamContinuation() {
        val views = GitHubResultViews(pageBytes = 4096)
        val route = "github_context__" + "a".repeat(100)
        val original = buildJsonObject {
            put("body", "value ".repeat(600))
            put(
                "next_continuation",
                buildJsonObject {
                    put("action", "list_commits")
                    put("page", 2)
                    put("ref", "b".repeat(40))
                }
            )
        }
        val shown = views.present("scope", "github_context", route, AgentToolResult("initial", ToolResultContent.Json(original), false))
        fun recovery(page: JsonObject) = page.getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        var issued = recovery(data(shown))
        val seen = mutableSetOf<String>()
        while (true) {
            assertTrue(seen.add(issued) && seen.size < 200)
            val local = views.read("scope", "github_context", route, issued, "resume")
            assertFalse(local.dispatched)
            val page = data(local)
            if (local.errorCode == "SAVED_VIEW_PAGE_CAPACITY") {
                val larger = recovery(page)
                assertEquals(issued.substringBeforeLast(':'), larger.substringBeforeLast(':'))
                assertTrue(larger.substringAfterLast(':').toInt() > issued.substringAfterLast(':').toInt())
                issued = larger
                continue
            }
            assertFalse(local.isError)
            assertTrue(page.toString().encodeToByteArray().size <= issued.substringAfterLast(':').toInt())
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) {
                val args = page.getValue("remote_continuations").jsonArray.single().jsonObject.getValue("call").jsonObject.getValue("arguments").jsonObject
                assertEquals(JsonPrimitive(2), args["page"])
                break
            }
            issued = cursor(page)
        }
    }

    @Test fun longJsonPointersAreIncludedInFragmentByteAccounting() {
        val views = GitHubResultViews(pageBytes = 2048)
        val key = "k".repeat(320)
        val value = "v".repeat(380)
        val source = buildJsonObject { put(key, value) }
        val first = views.present("scope", "github_read", "github_read", AgentToolResult("first", ToolResultContent.Json(source), false))
        assertFalse(first.isError)
        assertEquals(source, data(first).getValue("data"))
        val recovery = data(first).getValue("recovery_call").jsonObject.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content
        var page = data(views.read("scope", "github_read", "github_read", recovery, "recover"))
        val rebuilt = StringBuilder()
        var pages = 0
        while (true) {
            assertTrue(page.toString().encodeToByteArray().size <= 1536)
            for (fragment in page.getValue("fragments").jsonArray) {
                val row = fragment.jsonObject
                assertEquals("/$key", row.getValue("pointer").jsonPrimitive.content)
                assertEquals(rebuilt.length, row.getValue("offset").jsonPrimitive.int)
                rebuilt.append(row.getValue("value").jsonPrimitive.content)
            }
            if (page.getValue("local_page_complete").jsonPrimitive.boolean) break
            page = data(views.read("scope", "github_read", "github_read", cursor(page), "next"))
            assertTrue(++pages < 100)
        }
        assertEquals(value, rebuilt.toString())
    }

    @Test fun tagCommitContinuationUsesPinnedContextContractAndPreservesConnection() {
        val sha = "a".repeat(40)
        val source = Json.parseToJsonElement("""{"commit":{"sha":"$sha","continuation":{"action":"get_commit_detail","commit_sha":"$sha","ref":"$sha","page":2,"per_page":30,"include_patches":false}}}""").jsonObject
        val request = Json.parseToJsonElement("""{"action":"tag","tag_name":"v1","owner":"o","repo":"r"}""").jsonObject
        val first = data(GitHubResultViews().present("scope", "github_release", "github_release__active", AgentToolResult("tag", ToolResultContent.Json(source), false), request))
        val call = first.getValue("remote_continuations").jsonArray.single().jsonObject.getValue("call").jsonObject
        assertEquals(JsonPrimitive("github_context__active"), call["tool"])
        val args = call.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive("commit"), args["action"])
        assertEquals(JsonPrimitive(sha), args["commit_sha"])
        assertEquals(JsonPrimitive(2), args["page"])
        assertFalse(args.containsKey("tag_name"))
        assertTrue(ToolArgumentValidator.errors(args, GitHubOperationTool.definition("github_context").inputSchema).isEmpty())
    }

    @Test fun presentationSerializationDoesNotHoldTheSavedViewMonitor() {
        val views = GitHubResultViews()
        val payload = mapOf("title" to JsonPrimitive("Saved issue"))
        var traversals = 0
        val source = JsonObject(
            object : AbstractMap<String, JsonElement>() {
                override val entries: Set<Map.Entry<String, JsonElement>>
                    get() {
                        assertFalse("Reading the upstream JSON held the saved-view monitor", Thread.holdsLock(views))
                        traversals++
                        return payload.entries
                    }
            }
        )
        val upstream = AgentToolResult("source", ToolResultContent.Json(source), false)
        val before = traversals
        val result = views.present("scope", "github_read", "github_read", upstream)
        assertFalse(result.isError)
        assertTrue("Presentation must traverse the upstream JSON", traversals > before)
    }

    @Test fun fullSavedEvidenceReadsRejectMalformedUtf8EvenWithAReplacementTextHash() {
        fun gzip(bytes: ByteArray): ByteArray {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(bytes) }
            return output.toByteArray()
        }
        val text = "source 🚀 界"
        val valid = text.encodeToByteArray()
        val hash = GitHubRepositoryStateStore.digest(text)
        assertEquals(text, SavedJsonTextWindow.readAll(gzip(valid), text.length, hash, valid.size))
        assertTrue(runCatching { SavedJsonTextWindow.readAll(gzip(valid), text.length, hash, valid.size - 1) }.isFailure)
        assertTrue(runCatching { SavedJsonTextWindow.readAll(gzip(valid), text.length, "0".repeat(64), valid.size) }.isFailure)
        val malformed = byteArrayOf(0xC3.toByte(), 0x28)
        val replaced = malformed.decodeToString()
        assertTrue(
            runCatching {
                SavedJsonTextWindow.readAll(gzip(malformed), replaced.length, GitHubRepositoryStateStore.digest(replaced), 16)
            }.isFailure
        )
    }

    @Test fun oversizedMultibyteSourceKeepsItsExactUpstreamReceiptWithoutIssuingAPage() {
        val value = buildJsonObject {
            put("sha", "a".repeat(40))
            put("receipt", "confirmed")
            put("content", "界".repeat(1_400_000))
        }
        val original = AgentToolResult(
            "write",
            ToolResultContent.Json(value),
            false,
            executionReceipt = buildJsonObject { put("accepted_mutations", 1) }
        )
        val result = GitHubResultViews().present("scope", "github_commit", "github_commit", original)
        assertFalse(result.isError)
        assertEquals(original.dispatched, result.dispatched)
        assertEquals(original.content, result.retainedContent)
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("accepted_mutations"))
        assertEquals(JsonPrimitive("CAPACITY_REJECTED"), result.executionReceipt?.get("presentation_state"))
        assertEquals(
            JsonPrimitive("unavailable_" + GitHubRepositoryStateStore.digest(value.toString()).take(24)),
            result.executionReceipt?.get("saved_view_id")
        )
        assertEquals(JsonPrimitive("confirmed"), data(result).getValue("receipt").jsonObject["receipt"])
        assertFalse(data(result).containsKey("continuation_call"))
        assertTrue(data(result).toString().encodeToByteArray().size < 2048)
    }

    @Test fun presentationCapacityRetainsBoundedOriginalAndSeparateUpstreamOutcome() {
        val source = ToolResultContent.Json(
            buildJsonObject {
                put("sha", "a".repeat(40))
                put("receipt", "confirmed")
            }
        )
        val receipt = buildJsonObject { put("accepted_mutations", 1) }
        val original = AgentToolResult("write", source, false, executionReceipt = receipt)
        val result = GitHubResultViews(capacityBytes = 100).present("scope", "github_commit", "github_commit", original)
        assertFalse(result.isError)
        assertEquals(null, result.errorCode)
        assertEquals(original.dispatched, result.dispatched)
        assertEquals(source, result.retainedContent)
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("accepted_mutations"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("upstream_completed"))
        assertEquals(JsonPrimitive("COMPLETED"), result.executionReceipt?.get("upstream_execution_state"))
        assertEquals(JsonPrimitive("CAPACITY_REJECTED"), result.executionReceipt?.get("presentation_state"))
        assertEquals(JsonPrimitive("RETAINED_RESULT_CAPACITY"), result.executionReceipt?.get("presentation_error_code"))
        assertEquals(JsonPrimitive("UNAVAILABLE"), result.executionReceipt?.get("saved_view_persistence"))
        assertEquals(JsonPrimitive(true), result.executionReceipt?.get("original_available_for_retention"))
    }

    @Test fun presentationCapacityKeepsARefusedUpstreamOutcomeAndDoesNotInventADispatch() {
        val source = ToolResultContent.Json(buildJsonObject { put("message", "Access denied") })
        val original = AgentToolResult(
            "refused",
            source,
            true,
            dispatched = false,
            errorCode = "GITHUB_WRITE_BLOCKED",
            executionReceipt = buildJsonObject { put("accepted_mutations", 0) }
        )
        val result = GitHubResultViews(capacityBytes = 100).present("scope", "github_commit", "github_commit", original)
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals("GITHUB_WRITE_BLOCKED", result.errorCode)
        assertEquals(source, result.retainedContent)
        assertEquals(JsonPrimitive(0), result.executionReceipt?.get("accepted_mutations"))
        assertEquals(JsonPrimitive(false), result.executionReceipt?.get("upstream_completed"))
        assertEquals(JsonPrimitive("FAILED"), result.executionReceipt?.get("upstream_execution_state"))
        assertEquals(JsonPrimitive("GITHUB_WRITE_BLOCKED"), result.executionReceipt?.get("upstream_error_code"))
        assertEquals(JsonPrimitive("RETAINED_RESULT_CAPACITY"), result.executionReceipt?.get("presentation_error_code"))
        assertEquals(JsonPrimitive("UNAVAILABLE"), result.executionReceipt?.get("saved_view_persistence"))
    }
}
