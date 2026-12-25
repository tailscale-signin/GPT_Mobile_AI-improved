package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubReplayRecovery
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubPaginationJournal
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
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

class GitHubPaginationRuntimeResumeTest {
    @Test fun reopenedStoreResumesIssuedContinuationWithOriginalCoverageIdentity() = runTest {
        val directory = Files.createTempDirectory("github-pagination-runtime").toFile()
        try {
            val requestedPages = mutableListOf<Int>()
            val backend = object : AgentTool {
                override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    val page = (arguments["page"] as? JsonPrimitive)?.content?.toInt() ?: 1
                    requestedPages += page
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put("items", JsonArray(listOf(buildJsonObject { put("id", page) })))
                                put("has_more", page == 1)
                                put("total_count", 2)
                            }
                        ),
                        false
                    )
                }
            }
            val scope = "same-authorized-scope"
            val originalJournal = GitHubPaginationJournal(GitHubRepositoryStateStore(directory), scope)
            val original = GitHubOperationTool(
                "github_release",
                backend,
                scope,
                loadPaginationCheckpoint = originalJournal::load,
                savePaginationCheckpoint = originalJournal::save
            )
            val first = original.execute(
                "first",
                buildJsonObject {
                    put("action", "list")
                    put("owner", "o")
                    put("repo", "r")
                    put("per_page", 1)
                }
            )
            assertFalse(first.isError)
            val firstData = ((first.retainedContent ?: first.content) as ToolResultContent.Json).value.jsonObject
            val firstProgress = firstData.getValue("pagination_progress").jsonObject
            val queryId = (firstProgress.getValue("query_id") as JsonPrimitive).content
            assertEquals(JsonPrimitive("RETAINED"), firstData["pagination_checkpoint_state"])
            assertEquals(JsonPrimitive(false), firstData["complete"])
            assertEquals(JsonPrimitive(1), firstProgress["unique_records_observed"])
            val issued = (first.content as ToolResultContent.Json).value.jsonObject.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject

            // Reopen the production store so the continuation cannot use the first instance's cache.
            val restoredJournal = GitHubPaginationJournal(GitHubRepositoryStateStore(directory), scope)
            var loadedQuery: String? = null
            val restored = GitHubOperationTool(
                "github_release",
                backend,
                scope,
                views = GitHubResultViews(),
                loadPaginationCheckpoint = { key ->
                    loadedQuery = key
                    restoredJournal.load(key)
                },
                savePaginationCheckpoint = restoredJournal::save
            )
            val second = restored.execute("second", issued)
            assertFalse(second.isError)
            assertEquals(queryId, loadedQuery)
            assertEquals(listOf(1, 2), requestedPages)
            val secondData = ((second.retainedContent ?: second.content) as ToolResultContent.Json).value.jsonObject
            val progress = secondData.getValue("pagination_progress").jsonObject
            assertEquals(firstProgress["query_id"], progress["query_id"])
            assertEquals(firstProgress["operation_id"], progress["operation_id"])
            assertEquals(JsonPrimitive(2), progress["completed_pages"])
            assertEquals(JsonPrimitive(2), progress["unique_records_observed"])
            assertEquals(JsonPrimitive(true), progress["contiguous_from_first_page"])
            assertEquals(JsonPrimitive(true), secondData["complete"])
            assertEquals(JsonPrimitive(false), secondData["has_more"])
            assertEquals(JsonPrimitive("RETAINED"), secondData["pagination_checkpoint_state"])

            // A further store reconstruction must retain both pages, including the first page's identity.
            val persisted = requireNotNull(GitHubPaginationJournal(GitHubRepositoryStateStore(directory), scope).load(queryId))
            assertEquals(JsonPrimitive(queryId), persisted["query_id"])
            assertEquals(listOf(JsonPrimitive(1), JsonPrimitive(2)), (persisted.getValue("pages") as JsonArray).map { it.jsonObject["page"] })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun productionRecipesKeepDefaultPageSizesAndResolvedCommitIdentityAcrossRestart() = runTest {
        val sha = "a".repeat(40)
        for ((selection, pageSize) in listOf(
            Triple("github_context", "branches", "list_branches"),
            Triple("github_context", "commits", "list_commits"),
            Triple("github_release", "tags", "list_tags"),
            Triple("github_release", "list", "list_releases")
        ).flatMap { listOf(it to 30, it to 100) }) {
            val (operation, action, nativeAction) = selection
            val checkpoints = linkedMapOf<String, JsonObject>()
            val received = mutableListOf<JsonObject>()
            var restoredKey: String? = null
            val backend = object : AgentTool {
                override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    received += arguments
                    val page = (arguments["page"] as? JsonPrimitive)?.content?.toInt() ?: 1
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Json(
                            buildJsonObject {
                                put(
                                    "items",
                                    JsonArray(
                                        (if (page == 1) 1..pageSize else pageSize + 1..pageSize + 1).map { id ->
                                            buildJsonObject {
                                                put("id", id)
                                                put("name", "item-$id")
                                                put("sha", id.toString(16).padStart(40, '0'))
                                            }
                                        }
                                    )
                                )
                                put("has_more", page == 1)
                                if (action == "commits") put("commit_sha", sha)
                                if (page == 1) {
                                    put(
                                        "continuation",
                                        buildJsonObject {
                                            put("action", nativeAction)
                                            put("page", 2)
                                            put("per_page", pageSize)
                                            if (action == "commits") {
                                                put("ref", sha)
                                                put("commit_sha", sha)
                                            }
                                        }
                                    )
                                }
                            }
                        ),
                        false
                    )
                }
            }
            fun facade() = GitHubOperationTool(
                operation,
                backend,
                "same-authorized-scope",
                views = GitHubResultViews(),
                loadPaginationCheckpoint = { key ->
                    restoredKey = key
                    checkpoints[key]
                },
                savePaginationCheckpoint = { id, snapshot -> checkpoints[id] = GitHubPaginationJournal.merge(checkpoints[id], snapshot) }
            )
            val original = buildJsonObject {
                put("owner", "OWNER")
                put("repo", "REPO")
                put("action", action)
                put("ref", "main")
                if (pageSize == 100) put("per_page", pageSize)
            }
            val first = facade().execute("first", original)
            assertFalse("$action first page: ${first.content}", first.isError)
            val initial = ((first.retainedContent ?: first.content) as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(pageSize), initial.getValue("pagination_progress").jsonObject["unique_records_observed"])
            assertEquals(JsonPrimitive(true), initial["has_more"])
            val recorded = buildJsonObject {
                put("tool", operation)
                put("arguments", original)
                put("success", true)
                put("trusted", true)
                put("view", (first.content as ToolResultContent.Json).value)
                put("retained_result_complete", true)
                put("result_sha256", GitHubEvidenceBook.digest(initial.toString()))
                first.executionReceipt?.get("retained_remote_continuations")?.let { put("retained_remote_continuations", it) }
            }
            val issued = GitHubTestChecklist.pendingPages(mapOf("first" to recorded)).single().getValue("arguments").jsonObject
            assertEquals(JsonPrimitive(pageSize), issued["per_page"])
            if (action == "commits") assertEquals(JsonPrimitive(sha), issued["commit_sha"])
            val query = checkpoints.keys.single()
            val resumed = facade().execute("second", issued)
            assertFalse("$action resumed page: ${resumed.content}", resumed.isError)
            assertEquals(query, restoredKey)
            assertEquals(1, checkpoints.size)
            val data = ((resumed.retainedContent ?: resumed.content) as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(true), data["complete"])
            assertEquals(JsonPrimitive(2), data.getValue("pagination_progress").jsonObject["completed_pages"])
            assertEquals(JsonPrimitive(pageSize + 1), data.getValue("pagination_progress").jsonObject["unique_records_observed"])
            assertEquals(2, received.size)
        }
    }

    @Test fun reconstructedFacadeRestoresBeforeDispatchAndCompletesTheOriginalTraversal() = runTest {
        val checkpoints = linkedMapOf<String, JsonObject>()
        val received = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                received += arguments
                val page = (arguments["page"] as? JsonPrimitive)?.content?.toInt() ?: 1
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("items", JsonArray(listOf(buildJsonObject { put("id", page) })))
                            put("has_more", page == 1)
                        }
                    ),
                    false
                )
            }
        }
        fun facade() = GitHubOperationTool(
            "github_release",
            backend,
            "same-authorized-scope",
            views = GitHubResultViews(),
            loadPaginationCheckpoint = { checkpoints[it] },
            savePaginationCheckpoint = { id, snapshot -> checkpoints[id] = GitHubPaginationJournal.merge(checkpoints[id], snapshot) }
        )
        val first = facade().execute(
            "first",
            buildJsonObject {
                put("action", "list")
                put("owner", "o")
                put("repo", "r")
                put("per_page", 1)
            }
        )
        assertFalse(first.isError)
        assertEquals(1, checkpoints.size)
        val call = (first.content as ToolResultContent.Json).value.jsonObject.getValue("continuation_call").jsonObject
        val resumed = facade().execute("second", call.getValue("arguments").jsonObject)
        assertFalse(resumed.isError)
        val data = ((resumed.retainedContent ?: resumed.content) as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), data["complete"])
        assertEquals(JsonPrimitive(2), data.getValue("pagination_progress").jsonObject["completed_pages"])
        assertEquals(JsonPrimitive("RETAINED"), data["pagination_checkpoint_state"])
        assertEquals(2, received.size)
        assertEquals(JsonPrimitive(2), received.last()["page"])
    }

    @Test fun expiredOrMismatchedCheckpointFailsBeforeTheBackendReceivesTheContinuation() = runTest {
        val boundary = GitHubPaginationBoundary(epochMillis = { 1000 })
        val first = buildJsonObject {
            put("action", "list_releases")
            put("owner", "o")
            put("repo", "r")
            put("page", 1)
        }
        val result = boundary.assessPage(
            "github_release",
            first,
            buildJsonObject {
                put("items", JsonArray(emptyList()))
                put("has_more", false)
            }
        )
        val snapshot = requireNotNull(boundary.checkpoint("github_release", first, result.data)).second
        var calls = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                error("Invalid continuation reached the remote backend")
            }
        }
        val facade = GitHubOperationTool("github_release", backend, "scope", loadPaginationCheckpoint = { snapshot })
        val failure = facade.execute("expired", JsonObject(first + mapOf("action" to JsonPrimitive("list"), "page" to JsonPrimitive(2))))
        assertTrue(failure.isError)
        assertFalse(failure.dispatched)
        assertEquals(0, calls)
        val data = (failure.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED"), data["reason"])
        val expected = JsonObject(first + mapOf("action" to JsonPrimitive("list"), "page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        assertEquals(expected, data.getValue("correction_call").jsonObject["arguments"])
        assertEquals(JsonPrimitive(false), data["complete"])
        val call = ProviderEvent.ToolCall(
            "expired",
            facade.definition.name,
            JsonObject(first + mapOf("action" to JsonPrimitive("list"), "page" to JsonPrimitive(2)))
        )
        val oldPage = ProviderEvent.ToolCall("old-first-page", facade.definition.name, expected)
        val exchanges = listOf(
            AgentToolExchange(listOf(oldPage), emptyList()),
            AgentToolExchange(listOf(call), listOf(failure))
        )
        val tools = listOf(facade.definition)
        val restart = requireNotNull(GitHubReplayRecovery.nextExpiredCheckpointRead(exchanges, tools))
        assertEquals(expected, restart.arguments)
        assertEquals(facade.definition.name, restart.name)
        val investigation = dev.chungjungsoo.gptmobile.data.agent.GitHubInvestigationProgress()
        assertTrue(investigation.claimExpiredRestartGrace(restart))
        assertFalse(investigation.partialPageAdvanced)
        assertFalse(investigation.claimExpiredRestartGrace(restart))
        assertFalse(investigation.claimExpiredRestartGrace(null))
        assertEquals(null, GitHubReplayRecovery.nextExpiredCheckpointRead(exchanges + AgentToolExchange(listOf(restart), emptyList()), tools))
        assertEquals(null, GitHubReplayRecovery.nextExpiredCheckpointRead(exchanges, emptyList()))
        val untrusted = AgentToolExchange(listOf(call), listOf(failure.copy(executionReceipt = null)))
        assertEquals(null, GitHubReplayRecovery.nextExpiredCheckpointRead(listOf(untrusted), tools))
    }

    @Test fun expiredIssueCursorOffersAnExplicitRestartWithItsFilters() = runTest {
        val first = buildJsonObject {
            put("action", "list")
            put("owner", "o")
            put("repo", "r")
            put("state", "all")
            put("sort", "created")
            put("direction", "asc")
            put("per_page", 100)
        }
        val native = requireNotNull(GitHubOperationTool.nativeArguments("github_issue", first))
        val old = GitHubPaginationBoundary(epochMillis = { 1000 })
        val result = old.assessPage(
            "github_issue",
            native,
            buildJsonObject {
                put("items", JsonArray(listOf(buildJsonObject { put("id", 1) })))
                put("has_more", true)
                put("total_count", 2959)
            }
        )
        val snapshot = requireNotNull(old.checkpoint("github_issue", native, result.data)).second
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                error("An expired issue continuation must not reach the backend")
        }
        val facade = GitHubOperationTool("github_issue", backend, "scope", loadPaginationCheckpoint = { snapshot })
        val continuation = JsonObject(first + mapOf("page" to JsonPrimitive(2), "after" to JsonPrimitive("scope:2:cursor")))
        val failure = facade.execute("expired", continuation)
        val data = (failure.content as ToolResultContent.Json).value.jsonObject
        assertTrue(failure.isError)
        assertFalse(failure.dispatched)
        assertEquals(JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED"), data["reason"])
        val restart = JsonObject(first + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        assertEquals(restart, data.getValue("correction_call").jsonObject["arguments"])
        assertEquals(
            null,
            GitHubReplayRecovery.nextExpiredCheckpointRead(
                listOf(AgentToolExchange(listOf(ProviderEvent.ToolCall("expired", facade.definition.name, continuation)), listOf(failure))),
                listOf(facade.definition)
            )
        )
    }

    @Test fun exactIssuedOpaqueCursorRestartsOnlyAfterCheckpointAndCurrentAuthorityValidation() = runTest {
        val first = buildJsonObject {
            put("action", "list")
            put("owner", "o")
            put("repo", "r")
            put("state", "all")
            put("sort", "updated")
            put("direction", "desc")
            put("per_page", 10)
        }
        val token = "scope:2:issued-cursor"
        val native = requireNotNull(GitHubOperationTool.nativeArguments("github_issue", first))
        val old = GitHubPaginationBoundary(epochMillis = { 1000 })
        val result = old.assessPage(
            "github_issue",
            native,
            buildJsonObject {
                put("items", JsonArray(listOf(buildJsonObject { put("id", 1) })))
                put("has_more", true)
                put(
                    "continuation",
                    buildJsonObject {
                        put("action", "list_issues")
                        put("page", 2)
                        put("after", token)
                    }
                )
            }
        )
        val snapshot = requireNotNull(old.checkpoint("github_issue", native, result.data)).second
        val continuation = JsonObject(first + mapOf("page" to JsonPrimitive(2), "after" to JsonPrimitive(token)))
        val expected = JsonObject(first + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        val calls = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls += arguments
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("items", JsonArray(listOf(buildJsonObject { put("id", 99) })))
                            put("has_more", false)
                        }
                    ),
                    false
                )
            }
        }
        val facade = GitHubOperationTool("github_issue", backend, "scope", loadPaginationCheckpoint = { snapshot })
        suspend fun restart(args: JsonObject): ProviderEvent.ToolCall? {
            val failure = facade.execute("expired", args)
            assertTrue(failure.isError)
            assertFalse(failure.dispatched)
            return GitHubReplayRecovery.nextExpiredCheckpointRead(
                listOf(AgentToolExchange(listOf(ProviderEvent.ToolCall("expired", facade.definition.name, args)), listOf(failure))),
                listOf(facade.definition)
            )
        }
        assertEquals(null, restart(JsonObject(continuation + ("after" to JsonPrimitive("other:2:issued-cursor")))))
        assertEquals(null, restart(JsonObject(continuation + ("page" to JsonPrimitive(3)))))
        assertEquals(null, restart(JsonObject(continuation + ("repo" to JsonPrimitive("other")))))
        val malformed = JsonObject(snapshot + ("issued_issue_cursors" to JsonPrimitive("not a cursor map")))
        val conflicting = GitHubPaginationJournal.merge(
            snapshot,
            JsonObject(
                snapshot + (
                    "issued_issue_cursors" to buildJsonObject {
                        put(GitHubRepositoryStateStore.digest("scope:2:other-issued-cursor"), 2)
                    }
                    )
            )
        )
        val continuationNative = requireNotNull(GitHubOperationTool.nativeArguments("github_issue", continuation))
        for (time in listOf(1_001L, 3_600_000L)) {
            val boundary = GitHubPaginationBoundary(epochMillis = { time })
            assertEquals("INCONSISTENT", boundary.restore("github_issue", continuationNative, conflicting))
            assertTrue(boundary.needsRestore("github_issue", continuationNative))
        }
        for (checkpoint in listOf(malformed, conflicting)) {
            val restored = GitHubOperationTool("github_issue", backend, "scope", loadPaginationCheckpoint = { checkpoint })
            val rejected = restored.execute("bad-checkpoint", continuation)
            assertTrue(rejected.isError)
            assertFalse(rejected.dispatched)
            assertEquals(null, rejected.executionReceipt?.get("issued_cursor_sha256"))
            val body = (rejected.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(false), body["cursor_issuance_verified"])
            assertEquals(expected, body.getValue("fresh_query_proposal").jsonObject["arguments"])
            assertFalse("correction_call" in body)
            assertFalse(body.toString().contains(token))
        }
        var authorityChecks = 0
        val revoked = GitHubOperationTool(
            "github_issue",
            backend,
            "scope",
            validateSavedViewAccess = {
                authorityChecks++
                check(authorityChecks == 1) { "Authority changed during restore" }
            },
            loadPaginationCheckpoint = { snapshot }
        )
        val denied = revoked.execute("revoked", continuation)
        assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", denied.errorCode)
        assertFalse(denied.dispatched)
        assertEquals(null, denied.executionReceipt?.get("issued_cursor_sha256"))
        assertEquals(2, authorityChecks)
        assertTrue(calls.isEmpty())
        val restart = requireNotNull(restart(continuation))
        assertEquals(expected, restart.arguments)
        val fresh = facade.execute(restart.callId, restart.arguments)
        assertFalse(fresh.isError)
        assertEquals(1, calls.size)
        assertEquals(JsonPrimitive(1), calls.single()["page"])
        assertFalse("after" in calls.single())
        val data = ((fresh.retainedContent ?: fresh.content) as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(1), data.getValue("pagination_progress").jsonObject["unique_records_observed"])
        assertTrue(data.getValue("pagination_progress").jsonObject["operation_id"] != result.data.getValue("pagination_progress").jsonObject["operation_id"])
    }

    @Test fun rejectedNumberedReadOffersScopedRestartWithoutDispatch() = runTest {
        for ((operation, action) in listOf("github_ci" to "runs", "github_context" to "branches")) {
            var calls = 0
            val backend = object : AgentTool {
                override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
                override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                    calls++
                    error("Invalid continuation reached the remote backend")
                }
            }
            val args = buildJsonObject {
                put("owner", "o")
                put("repo", "r")
                put("action", action)
                put("page", 2)
                put("per_page", 10)
            }
            val facade = GitHubOperationTool(operation, backend, "scope", loadPaginationCheckpoint = { JsonObject(emptyMap()) })
            val failure = facade.execute("rejected-page", args)
            assertTrue(failure.isError)
            assertFalse(failure.dispatched)
            assertEquals(0, calls)
            val data = (failure.content as ToolResultContent.Json).value.jsonObject
            assertEquals(JsonPrimitive(false), data["complete"])
            val correction = data.getValue("correction_call").jsonObject
            assertEquals(JsonPrimitive(facade.definition.name), correction["tool"])
            assertEquals(JsonObject(args + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true))), correction["arguments"])
        }
    }

    @Test fun rejectedCommitContinuationOffersScopedRestartWithoutClaimingCoverage() = runTest {
        val revision = "a".repeat(40)
        val requests = mutableListOf<JsonObject>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                requests += arguments
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("items", JsonArray(listOf(buildJsonObject { put("sha", "b".repeat(40)) })))
                            put("has_more", false)
                            put("commit_sha", revision)
                        }
                    ),
                    false
                )
            }
        }
        val args = buildJsonObject {
            put("action", "commits")
            put("owner", "o")
            put("repo", "r")
            put("ref", revision)
            put("commit_sha", revision)
            put("per_page", 10)
            put("page", 2)
        }
        val malformed = GitHubOperationTool("github_context", backend, "scope", loadPaginationCheckpoint = { JsonObject(emptyMap()) })
        val checkpointFailure = malformed.execute("checkpoint-failure", args)
        assertTrue(checkpointFailure.isError)
        assertFalse(checkpointFailure.dispatched)
        assertTrue(requests.isEmpty())
        val checkpointData = (checkpointFailure.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(false), checkpointData["complete"])
        val expected = JsonObject(args + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
        assertEquals(expected, checkpointData.getValue("correction_call").jsonObject["arguments"])

        val facade = GitHubOperationTool("github_context", backend, "scope")
        assertTrue(facade.execute("sparse-terminal", args).isError)
        val beyond = facade.execute("beyond-terminal", JsonObject(args + ("page" to JsonPrimitive(3))))
        assertTrue(beyond.isError)
        assertFalse(beyond.dispatched)
        assertEquals("GITHUB_PAGINATION_INCOMPLETE", beyond.errorCode)
        assertEquals(1, requests.size)
        val beyondData = (beyond.content as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(false), beyondData["complete"])
        assertEquals(expected, beyondData.getValue("correction_call").jsonObject["arguments"])
    }

    @Test fun failedPageKeepsLastSuccessfulCheckpointForExactResumedDispatch() = runTest {
        val checkpoints = linkedMapOf<String, JsonObject>()
        val received = mutableListOf<Int>()
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                val page = (arguments["page"] as? JsonPrimitive)?.content?.toInt() ?: 1
                received += page
                if (received == listOf(1, 2)) return AgentToolResult(callId, ToolResultContent.Text("Read failed"), true, errorCode = "GITHUB_TRANSIENT_SERVER")
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("items", JsonArray(listOf(buildJsonObject { put("id", page) })))
                            put("has_more", page == 1)
                        }
                    ),
                    false
                )
            }
        }
        fun facade() = GitHubOperationTool(
            "github_release",
            backend,
            "scope",
            views = GitHubResultViews(),
            loadPaginationCheckpoint = { checkpoints[it] },
            savePaginationCheckpoint = { id, snapshot -> checkpoints[id] = GitHubPaginationJournal.merge(checkpoints[id], snapshot) }
        )
        val first = facade().execute(
            "first",
            buildJsonObject {
                put("action", "list")
                put("owner", "o")
                put("repo", "r")
            }
        )
        val continuation = (first.content as ToolResultContent.Json).value.jsonObject.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject
        val successful = checkpoints.toMap()
        assertTrue(facade().execute("failed", continuation).isError)
        assertEquals(successful, checkpoints)
        val resumed = facade().execute("resumed", continuation)
        assertFalse(resumed.isError)
        val data = ((resumed.retainedContent ?: resumed.content) as ToolResultContent.Json).value.jsonObject
        assertEquals(JsonPrimitive(true), data["complete"])
        assertEquals(listOf(1, 2, 2), received)
    }

    @Test fun currentAuthorityMustBeRevalidatedBeforeLoadingTheRetainedTraversal() = runTest {
        var loads = 0
        var calls = 0
        val backend = object : AgentTool {
            override val definition = AgentToolDefinition("github", "fixture", JsonObject(emptyMap()))
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
                calls++
                error("Unverified authorization reached the remote backend")
            }
        }
        val facade = GitHubOperationTool(
            "github_release",
            backend,
            "scope",
            validateSavedViewAccess = { error("Authorization changed") },
            loadPaginationCheckpoint = {
                loads++
                null
            }
        )
        val failure = facade.execute(
            "guarded",
            buildJsonObject {
                put("action", "list")
                put("owner", "o")
                put("repo", "r")
                put("page", 2)
            }
        )
        assertTrue(failure.isError)
        assertFalse(failure.dispatched)
        assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", failure.errorCode)
        assertEquals(0, loads)
        assertEquals(0, calls)
    }
}
