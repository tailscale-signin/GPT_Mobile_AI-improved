package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubTaskSourceRejected
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.PreparableAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubBoundRepositoryToolTest {
    private val selected = GitHubRepositoryContext("selected", "repository", "main")

    @Test fun taskSourceBindingRunsAfterRepositoryAdmissionAndRetainsActualArguments() = runTest {
        val delegate = RecordingTool("github_read__account")
        var boundReads = 0
        val bound = GitHubBoundRepositoryTool(delegate, selected, readSources = setOf("upstream/project"), sourceArguments = { definition, arguments ->
            assertEquals(delegate.definition, definition)
            assertEquals(JsonPrimitive("selected"), arguments["owner"])
            assertEquals(JsonPrimitive("repository"), arguments["repo"])
            boundReads++
            JsonObject(arguments + ("commit_sha" to JsonPrimitive("a".repeat(40))))
        })
        val result = bound.execute("source", buildJsonObject { put("path", "app/src/Main.kt") })
        assertFalse(result.isError)
        assertEquals(JsonPrimitive("a".repeat(40)), delegate.executed.single()["commit_sha"])
        assertEquals(delegate.executed.single(), result.executionReceipt?.get("canonical_arguments"))
        val upstream = buildJsonObject {
            put("owner", "upstream")
            put("repo", "project")
            put("path", "README.md")
            put("commit_sha", "b".repeat(40))
        }
        assertFalse(bound.execute("upstream", upstream).isError)
        assertEquals(upstream, delegate.executed.last())
        assertEquals(1, boundReads)
        val denied = bound.execute("foreign", JsonObject(upstream + ("owner" to JsonPrimitive("unselected"))))
        assertFalse(denied.dispatched)
        assertEquals(1, boundReads)
    }

    @Test fun preparedOperationRejectsAPrHeadChangedBeforeItsDispatch() = runTest {
        val delegate = RecordingTool("github_commit__account")
        var head = "a".repeat(40)
        val bound = GitHubBoundRepositoryTool(delegate, selected, sourceArguments = { _, arguments ->
            JsonObject(arguments + mapOf("branch" to JsonPrimitive("feature/current"), "expected_head_sha" to JsonPrimitive(head)))
        })
        val operation = bound.prepareExecution("write", buildJsonObject { put("action", "commit") })
        assertEquals(1, delegate.prepared)
        head = "b".repeat(40)
        val denied = operation()
        assertEquals("GITHUB_TASK_SOURCE_MISMATCH", denied.errorCode)
        assertFalse(denied.dispatched)
        assertTrue(delegate.executed.isEmpty())
        val refreshed = bound.prepareExecution("new-write", buildJsonObject { put("action", "commit") }).invoke()
        assertFalse(refreshed.isError)
        assertEquals(JsonPrimitive(head), delegate.executed.single()["expected_head_sha"])
    }

    @Test fun rejectedSourceOffersTheAcceptedReadWithoutDispatchingIt() = runTest {
        val delegate = RecordingTool("github_context__account")
        val accepted = buildJsonObject { put("ref", "feature/current") }
        val bound = GitHubBoundRepositoryTool(delegate, selected, sourceArguments = { _, _ ->
            throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_MISMATCH", "The explicit ref is outside this task's PR.", accepted)
        })
        val denied = bound.execute("status", buildJsonObject { put("ref", "main") })
        assertFalse(denied.dispatched)
        assertTrue(delegate.executed.isEmpty())
        val offer = (denied.content as ToolResultContent.Json).value.jsonObject.getValue("correction_call").jsonObject
        assertEquals(JsonPrimitive("github_context__account"), offer["tool"])
        assertEquals(accepted, offer["arguments"])
    }

    @Test fun sourceResolutionRejectionSurvivesDirectPreparedAndChildBoundaries() = runTest {
        val delegate = RecordingTool("github_read__account")
        val bound = GitHubBoundRepositoryTool(delegate, selected, sourceArguments = { _, _ ->
            throw GitHubTaskSourceRejected("GITHUB_TASK_SOURCE_REQUIRED", "Resolve the task's PR before reading its source.")
        })
        val arguments = buildJsonObject { put("path", "README.md") }
        val results = listOf(
            bound.execute("direct", arguments),
            bound.prepareExecution("prepared", arguments).invoke(),
            bound.withChildBudget { it }.execute("child", arguments)
        )
        for (result in results) {
            assertTrue(result.isError)
            assertFalse(result.dispatched)
            assertEquals("GITHUB_TASK_SOURCE_REQUIRED", result.errorCode)
        }
        assertTrue(delegate.executed.isEmpty())
        assertEquals(0, delegate.prepared)
    }

    private class RecordingTool(name: String) :
        PreparableAgentTool,
        OwnedAgentTool {
        override val definition = AgentToolDefinition(name, "Native authorized operation", buildJsonObject { put("type", "object") })
        override val managesExecutionBudget = true
        override val coordinatesChildWork = true
        override val executionOwner = AgentToolExecutionOwner.CLIENT
        val executed = mutableListOf<JsonObject>()
        var prepared = 0
        var childBindings = 0
        override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool {
            childBindings++
            return this
        }
        override suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult {
            prepared++
            return { execute(callId, arguments) }
        }
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            executed += arguments
            return AgentToolResult(callId, ToolResultContent.Json(arguments), isError = false)
        }
    }

    @Test fun numberedFollowUpCannotDispatchWritesOrRetargetThroughPreparedCalls() = runTest {
        val delegate = RecordingTool("github_pr__account")
        val target = GitHubReadReference(43, GitHubLookupRoute.PULL_REQUEST)
        val bound = GitHubBoundRepositoryTool(delegate, selected, readSources = setOf("outside/other"), readOnly = true, readReference = target)
        val valid = buildJsonObject {
            put("action", "context")
            put("pull_number", 43)
        }
        assertFalse(bound.execute("read", valid).isError)
        assertEquals(JsonPrimitive(selected.owner), delegate.executed.single()["owner"])
        assertEquals(JsonPrimitive(selected.repo), delegate.executed.single()["repo"])
        val foreign = JsonObject(valid + mapOf("owner" to JsonPrimitive("outside"), "repo" to JsonPrimitive("other")))
        assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", bound.execute("foreign", foreign).errorCode)
        assertFalse(bound.prepareExecution("foreign", foreign).invoke().dispatched)
        for (invalid in listOf(valid + ("action" to JsonPrimitive("merge")), valid + ("pull_number" to JsonPrimitive(42)), valid + ("view_cursor" to JsonPrimitive("other")))) {
            assertFalse(bound.execute("blocked", JsonObject(invalid)).dispatched)
            assertFalse(bound.prepareExecution("blocked", JsonObject(invalid)).invoke().dispatched)
        }
        assertEquals(1, delegate.executed.size)
        assertEquals(0, delegate.prepared)
    }

    @Test fun explicitForeignRepositoryAndUrlAliasesCannotDispatchOrPrepare() = runTest {
        for ((name, action) in listOf("github__account" to "resolve_context", "github__account" to "repo_status", "github__account" to "update_file", "github_context__account" to "resolve", "github_write__account" to "commit", "github_pr__account" to "merge")) {
            for (target in listOf("other/repository", "https://github.com/other/repository.git")) {
                val delegate = RecordingTool(name)
                val bound = GitHubBoundRepositoryTool(delegate, selected)
                val arguments = buildJsonObject {
                    put("action", action)
                    put("repo", target)
                }
                val direct = bound.execute("direct", arguments)
                val prepared = bound.prepareExecution("prepared", arguments).invoke()
                for (result in listOf(direct, prepared)) {
                    assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", result.errorCode)
                    assertFalse(result.dispatched)
                    assertTrue(result.isError)
                }
                assertEquals(0, delegate.prepared)
                assertTrue(delegate.executed.isEmpty())
            }
        }
    }

    @Test fun omittedAndNormalizedTargetsPinTheBoundRepositoryWithoutChangingBranchPaths() = runTest {
        val delegate = RecordingTool("github_context__account")
        val bound = GitHubBoundRepositoryTool(delegate, selected)
        for (extra in listOf(emptyMap(), mapOf("repo" to JsonPrimitive("https://github.com/SELECTED/REPOSITORY.git")), mapOf("owner" to JsonPrimitive("selected")), mapOf("repo" to JsonPrimitive("repository")))) {
            val arguments = JsonObject(extra + mapOf("action" to JsonPrimitive("resolve"), "ref" to JsonPrimitive("fix/foo"), "path" to JsonPrimitive("other/repository/file.kt")))
            val result = bound.execute("read", arguments)
            assertFalse(result.isError)
            val executed = delegate.executed.last()
            assertEquals(JsonPrimitive("selected"), executed["owner"])
            assertEquals(JsonPrimitive("repository"), executed["repo"])
            assertEquals(arguments["ref"], executed["ref"])
            assertEquals(arguments["path"], executed["path"])
            assertEquals(arguments["action"], executed["action"])
            assertEquals(executed, result.executionReceipt?.get("canonical_arguments"))
        }
    }

    @Test fun accountDiscoveryCannotRetargetTheFollowingRepositoryOperation() = runTest {
        val delegate = RecordingTool("github_context__account")
        val bound = GitHubBoundRepositoryTool(delegate, selected)
        val discovery = buildJsonObject {
            put("action", "repositories")
            put("query", "other/repository")
        }
        assertFalse(bound.execute("discover", discovery).isError)
        assertEquals(discovery, delegate.executed.single())
        assertEquals(
            "GITHUB_REPOSITORY_TARGET_MISMATCH",
            bound.execute(
                "retarget",
                buildJsonObject {
                    put("action", "resolve")
                    put("repo", "other/repository")
                }
            ).errorCode
        )
        bound.execute("selected", buildJsonObject { put("action", "status") })
        assertEquals(2, delegate.executed.size)
        assertEquals(JsonPrimitive("selected"), delegate.executed.last()["owner"])
        assertEquals(JsonPrimitive("repository"), delegate.executed.last()["repo"])
    }

    @Test fun suppliedUpstreamReadsKeepTheWriteDestinationAndExactRevisionSeparate() = runTest {
        val delegate = RecordingTool("github__account")
        val bound = GitHubBoundRepositoryTool(delegate, selected, readSources = setOf("upstream/project"))
        val arguments = buildJsonObject {
            put("action", "resolve_context")
            put("repo", "https://github.com/upstream/project.git")
            put("ref", "release/exact")
            put("path", "app/src/Main.kt")
        }
        val read = bound.prepareExecution("upstream", arguments).invoke()
        assertFalse(read.isError)
        assertEquals(JsonPrimitive("upstream"), delegate.executed.single()["owner"])
        assertEquals(JsonPrimitive("project"), delegate.executed.single()["repo"])
        assertEquals(arguments["ref"], delegate.executed.single()["ref"])
        assertEquals(arguments["path"], delegate.executed.single()["path"])
        assertEquals(delegate.executed.single(), read.executionReceipt?.get("canonical_arguments"))
        for (action in listOf("update_file", "commit_files", "create_branch")) {
            val denied = bound.execute("upstream-write", JsonObject(arguments + ("action" to JsonPrimitive(action))))
            assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", denied.errorCode)
            assertFalse(denied.dispatched)
        }
        bound.execute("destination", buildJsonObject { put("action", "commit_files") })
        assertEquals(2, delegate.executed.size)
        assertEquals(JsonPrimitive("selected"), delegate.executed.last()["owner"])
        assertEquals(JsonPrimitive("repository"), delegate.executed.last()["repo"])
    }

    @Test fun sourceAndLifecycleOperationsStillRequireTheBoundConnection() = runTest {
        for (name in listOf("github__account", "github_repository__account")) {
            val delegate = RecordingTool(name)
            val bound = GitHubBoundRepositoryTool(delegate, selected, connectionMatches = false, readSources = setOf("upstream/project"))
            val arguments = if (name.startsWith("github_repository")) {
                buildJsonObject {
                    put("action", "create")
                    put("destination_owner", "owner")
                    put("destination_repo", "new-project")
                    put("owner_type", "user")
                    put("visibility", "private")
                }
            } else {
                buildJsonObject {
                    put("action", "get_file_contents")
                    put("owner", "upstream")
                    put("repo", "project")
                }
            }
            val denied = bound.prepareExecution("wrong-account", arguments).invoke()
            assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", denied.errorCode)
            assertFalse(denied.dispatched)
            assertTrue(delegate.executed.isEmpty())
            assertEquals(0, delegate.prepared)
        }
    }

    @Test fun wrongConnectionBlocksRepositoryWorkWhilePreservingAccountDiscovery() = runTest {
        val delegate = RecordingTool("github__other_account")
        val bound = GitHubBoundRepositoryTool(delegate, selected, connectionMatches = false)
        assertFalse(bound.execute("list", buildJsonObject { put("action", "list_repositories") }).isError)
        val denied = bound.execute("write", buildJsonObject { put("action", "update_file") })
        assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", denied.errorCode)
        assertFalse(denied.dispatched)
        assertEquals(1, delegate.executed.size)
    }

    @Test fun cursorOnlyFacadesStayExactButRawActionsCannotUseCursorAsScopeBypass() = runTest {
        val compact = RecordingTool("github_read__account")
        val savedView = buildJsonObject { put("view_cursor", "authorized:fragment") }
        GitHubBoundRepositoryTool(compact, selected).execute("view", savedView)
        assertEquals(savedView, compact.executed.single())
        val raw = RecordingTool("github__account")
        val denied = GitHubBoundRepositoryTool(raw, selected).execute(
            "retarget",
            buildJsonObject {
                put("action", "resolve_context")
                put("repo", "other/repository")
                put("view_cursor", "not-an-escape")
            }
        )
        assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", denied.errorCode)
        assertTrue(raw.executed.isEmpty())
    }

    @Test fun malformedTargetsFailBeforePreparationAndDelegationContractsRemainIntact() = runTest {
        val delegate = RecordingTool("github__account")
        val bound = GitHubBoundRepositoryTool(delegate, selected)
        for (repo in listOf("https://github.com/selected/repository?redirect=other", "https://elsewhere.test/selected/repository", "selected/repository/extra")) {
            val result = bound.prepareExecution(
                "invalid",
                buildJsonObject {
                    put("action", "repo_status")
                    put("repo", repo)
                }
            ).invoke()
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
            assertFalse(result.dispatched)
        }
        assertEquals(0, delegate.prepared)
        assertTrue(delegate.executed.isEmpty())
        assertSame(delegate.definition, bound.definition)
        assertTrue(bound.managesExecutionBudget)
        assertTrue(bound.coordinatesChildWork)
        assertEquals(delegate.executionOwner, bound.executionOwner)
        val rebound = bound.withChildBudget { it } as PreparableAgentTool
        assertEquals(1, delegate.childBindings)
        val prepared = rebound.prepareExecution("allowed", buildJsonObject { put("action", "repo_status") }).invoke()
        assertEquals(1, delegate.prepared)
        assertEquals(JsonPrimitive("selected"), delegate.executed.single()["owner"])
        assertEquals(delegate.executed.single(), prepared.executionReceipt?.get("canonical_arguments"))
        val child = RecordingTool("github_write__account")
        val coordinator = object : AgentTool {
            override val definition = delegate.definition
            override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool = bind(child)
            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = error("Use the bound child")
        }
        val guardedChild = GitHubBoundRepositoryTool(coordinator, selected).withChildBudget { it }
        val denied = guardedChild.execute(
            "child",
            buildJsonObject {
                put("action", "commit")
                put("repo", "other/repository")
            }
        )
        assertEquals("GITHUB_REPOSITORY_TARGET_MISMATCH", denied.errorCode)
        assertFalse(denied.dispatched)
        assertTrue(child.executed.isEmpty())
    }
}
