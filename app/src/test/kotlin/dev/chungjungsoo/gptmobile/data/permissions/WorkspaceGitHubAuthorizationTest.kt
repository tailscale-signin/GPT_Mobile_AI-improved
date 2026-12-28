package dev.chungjungsoo.gptmobile.data.permissions

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.PreparableAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.dao.AgentRunDao
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection
import dev.chungjungsoo.gptmobile.data.github.GitHubBoundRepositoryTool
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubMcpRepositoryTool
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntent
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.repository.SettingRepository
import dev.chungjungsoo.gptmobile.data.repository.ToolConnectionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitHubAuthorizationTest {
    private val dao = mockk<ToolApprovalDao>(relaxed = true)
    private val runs = mockk<AgentRunDao>()
    private val database = mockk<ChatDatabaseV2> {
        every { toolApprovalDao() } returns dao
        every { agentRunDao() } returns runs
    }
    private val connection = ToolConnection("github", "GitHub", "github", "GITHUB", null, "BEARER", null, null, toolPolicy = "READ_ONLY")
    private val connections = mockk<ToolConnectionRepository> {
        coEvery { getConnection("github") } returns connection
        coEvery { gitHubWriteRisk(any()) } returns dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.Risk.UNCONFIRMED
    }
    private val settings = mockk<SettingRepository>()
    private val state = MutableStateFlow<ToolApproval?>(null)
    private val context = GitHubConversationContext("github", "owner", "repo", "working", "a".repeat(40), "profile", autoApproveTools = true)
    private val manager = ToolApprovalManager(database, connections, settings = settings)

    private fun configure(workspace: GitHubConversationContext = context, previous: String? = null) {
        coEvery { runs.getById("run") } returns AgentRun("run", 7, 1, 2, "profile", "provider", "model")
        coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(conversationGitHub = mapOf(7 to workspace))
        coEvery { dao.previousMatchingAction(any(), any(), any(), any(), any()) } returns previous
        coEvery { dao.insert(any()) } coAnswers {
            state.value = firstArg()
            1L
        }
        every { dao.observe(any()) } returns state
        coEvery { dao.claim(any()) } returns 1
    }

    @Test fun workspaceRepositoryToolsRunWithoutPerToolPrompts() = runTest {
        configure()
        for (action in listOf("create_branch", "commit_files", "create_pull_request", "repo_status")) {
            state.value = null
            assertTrue(manager.authorize("github", "run", action, "github", buildJsonObject { put("action", action) }))
            assertEquals("APPROVED", state.value?.state)
        }
    }

    @Test fun excessiveCredentialsCannotInheritWorkspaceApproval() = runTest {
        configure()
        coEvery { connections.gitHubWriteRisk(any()) } returns dev.chungjungsoo.gptmobile.data.github.GitHubCredentialScope.Risk.EXCESSIVE
        val failure = runCatching {
            manager.authorizeOrThrow("github", "run", "write", "github", buildJsonObject { put("action", "create_branch") })
        }.exceptionOrNull()
        assertEquals("GITHUB_CREDENTIAL_OVERPRIVILEGED", (failure as? ToolAuthorizationRejected)?.code)
        coVerify(exactly = 0) { dao.insert(any()) }
        coVerify(exactly = 0) { dao.claim(any()) }
    }

    @Test fun unrelatedRepositoryAndOrdinaryConversationRetainTheirPolicy() = runTest {
        configure()
        assertFalse(
            manager.authorize(
                "github",
                "run",
                "other",
                "github",
                buildJsonObject {
                    put("action", "create_branch")
                    put("owner", "someone-else")
                    put("repo", "repo")
                }
            )
        )
        configure(context.copy(toolAccess = dev.chungjungsoo.gptmobile.data.github.GitHubToolAccess.REVOKED))
        assertFalse(manager.authorize("github", "run", "ordinary", "github", buildJsonObject { put("action", "create_branch") }))
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test fun automaticPermissionNeverReplaysAnUncertainWrite() = runTest {
        configure(previous = "OUTCOME_UNKNOWN")
        assertFalse(manager.authorize("github", "run", "repeat", "github", buildJsonObject { put("action", "create_branch") }))
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test fun acceptedWorkspaceCollaborationDoesNotLeaveGenericPendingPrompts() = runTest {
        configure()
        for (action in listOf("pr_enable_auto_merge", "pr_dismiss_review", "issue_edit_comment")) {
            state.value = null
            assertTrue(manager.authorize("github", "run", action, "github", buildJsonObject { put("action", action) }))
            assertEquals("APPROVED", state.value?.state)
            assertFalse(requireNotNull(state.value).requiresExactConfirmation)
        }
    }

    @Test fun unknownModeWritesAreRejectedWithoutRequestingAGenericGrant() = runTest {
        configure()
        assertFalse(manager.authorize("github", "run", "unknown", "github", buildJsonObject { put("action", "invented_mutation") }))
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test fun legacyStartupFalseUsesTheSameAutomaticModePolicy() = runTest {
        configure(context.copy(autoApproveTools = false))
        assertTrue(manager.authorize("github", "run", "read", "github", buildJsonObject { put("action", "repo_status") }))
        assertEquals("APPROVED", state.value?.state)
    }

    @Test fun verifiedMcpUsesTheSelectedWorkspacePolicyWithoutAWritePrompt() = runTest {
        configure()
        coEvery { connections.getConnection("github") } returns connection.copy(type = "MCP", endpointUrl = "https://api.githubcopilot.com/mcp")
        assertTrue(
            manager.authorize(
                "github",
                "run",
                "mcp-write",
                "create_pull_request",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                }
            )
        )
        assertEquals("APPROVED", state.value?.state)
    }

    @Test fun unrelatedMcpAndAnotherAccountCannotInheritGitHubMode() = runTest {
        configure()
        coEvery { connections.getConnection("github") } returns connection.copy(type = "MCP", endpointUrl = "https://unrelated.example/mcp")
        assertFalse(
            manager.authorize(
                "github",
                "run",
                "other-mcp",
                "create_pull_request",
                buildJsonObject {
                    put("owner", "owner")
                    put("repo", "repo")
                }
            )
        )
        coEvery { connections.getConnection("github") } returns connection.copy(connectionUid = "other-account")
        assertFalse(manager.authorize("github", "run", "other-account", "github", buildJsonObject { put("action", "repo_status") }))
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test fun revokedModeDuringTheClaimNeverReleasesExecution() = runTest {
        configure()
        coEvery { dao.claim(any()) } coAnswers {
            coEvery { settings.getFeatureSettings() } returns AppFeatureSettings(conversationGitHub = mapOf(7 to context.copy(toolAccess = dev.chungjungsoo.gptmobile.data.github.GitHubToolAccess.REVOKED)))
            1
        }
        assertFalse(manager.authorize("github", "run", "revoked", "github", buildJsonObject { put("action", "create_branch") }))
        coVerify { dao.finish("run:revoked", "DENIED") }
    }

    @Test fun automaticModeDoesNotOverrideTheAcceptedTaskRestriction() = runTest {
        configure()
        val intent = dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntent.compile("Implement the repair. Do not merge the pull request.")
        val allowed = kotlinx.coroutines.withContext(dev.chungjungsoo.gptmobile.data.github.GitHubTaskIntentScope(intent)) {
            manager.authorize(
                "github",
                "run",
                "forbidden-merge",
                "github",
                buildJsonObject {
                    put("action", "merge_pull_request")
                    put("pull_number", 7)
                }
            )
        }
        assertFalse(allowed)
        coVerify(exactly = 0) { dao.insert(any()) }
    }

    @Test fun nativeAcceptedSourceReadsReachAutomaticAdmissionWithoutAllowingForeignWritesOrInventedSources() = runTest {
        configure()
        val backend = ApprovalBackend("github")
        val wrapped = GitHubBoundRepositoryTool(backend, GitHubRepositoryContext("owner", "repo", "working"), readSources = setOf("upstream/project"))
        val read = sourceArguments("get_file_contents")
        assertFalse(wrapped.execute("source-read", read).isError)
        assertFalse(wrapped.prepareExecution("prepared-read", read).invoke().isError)
        assertEquals(2, backend.dispatched)
        assertTrue(wrapped.execute("foreign-write", sourceArguments("update_file")).isError)
        assertTrue(wrapped.execute("unaccepted-source", JsonObject(read + ("owner" to JsonPrimitive("other")))).isError)
        assertFalse(manager.authorize("github", "run", "forged-source", "github", JsonObject(read + ("readSources" to JsonArray(listOf(JsonPrimitive("upstream/project"))))), backend.definition.inputSchema))
        val wrongAccount = GitHubBoundRepositoryTool(backend, GitHubRepositoryContext("owner", "repo", "working"), connectionMatches = false, readSources = setOf("upstream/project"))
        assertTrue(wrongAccount.execute("wrong-account", read).isError)
        assertEquals(2, backend.dispatched)
    }

    @Test fun verifiedMcpAcceptedSourceReadsAndSavedCustomSchemasPreserveTheirReadOnlyAuthority() = runTest {
        configure()
        var current = connection.copy(type = "MCP", endpointUrl = "https://api.githubcopilot.com/mcp", approvedReadTools = "inspect_repository_document\npush_files")
        coEvery { connections.getConnection("github") } answers { current }
        val destination = GitHubRepositoryContext("owner", "repo", "working")
        val read = sourceArguments()
        val known = ApprovalBackend("get_file_contents")
        val reader = GitHubMcpRepositoryTool(known, destination, "get_file_contents", readSources = setOf("upstream/project"))
        assertFalse(reader.execute("mcp-read", read).isError)
        assertFalse(reader.prepareExecution("mcp-prepared-read", read).invoke().isError)
        val custom = ApprovalBackend("inspect_repository_document")
        val granted = GitHubMcpRepositoryTool(custom, destination, "inspect_repository_document", approvedReadOnly = true, readSources = setOf("upstream/project"))
        assertFalse(granted.execute("custom-read", read).isError)
        assertFalse(granted.prepareExecution("custom-prepared", read).invoke().isError)
        assertTrue(granted.execute("custom-unaccepted", JsonObject(read + ("owner" to JsonPrimitive("other")))).isError)
        val write = ApprovalBackend("push_files")
        val falselyRead = GitHubMcpRepositoryTool(write, destination, "push_files", approvedReadOnly = true, readSources = setOf("upstream/project"))
        assertTrue(falselyRead.execute("write-is-not-read", read).isError)
        assertEquals(0, write.dispatched)
        current = current.copy(approvedReadTools = "")
        assertTrue(granted.execute("custom-grant-revoked", read).isError)
        assertEquals(2, custom.dispatched)
        val unknown = ApprovalBackend("new_remote_mutation")
        val annotationOnly = GitHubMcpRepositoryTool(unknown, destination, "new_remote_mutation", approvedReadOnly = true, readSources = setOf("upstream/project"))
        assertTrue(annotationOnly.execute("unreviewed-read", read).isError)
        current = current.copy(connectionUid = "other-account", approvedReadTools = "inspect_repository_document")
        assertTrue(reader.execute("foreign-mcp-account", read).isError)
        assertEquals(2, known.dispatched)
    }

    @Test fun officialMcpNamesCannotBypassAcceptedMergePushPathCloseOrConditionalRestrictions() = runTest {
        configure()
        coEvery { connections.getConnection("github") } returns connection.copy(type = "MCP", endpointUrl = "https://api.githubcopilot.com/mcp")
        val files = JsonArray(
            listOf(
                buildJsonObject {
                    put("path", "protected.kt")
                    put("content", "change")
                }
            )
        )
        val cases = listOf(
            Triple("Do not merge pull request #7.", "merge_pull_request", buildJsonObject { put("pullNumber", 7) }),
            Triple("Do not push.", "push_files", buildJsonObject { put("files", files) }),
            Triple("Do not change protected.kt.", "push_files", buildJsonObject { put("files", files) }),
            Triple("Do not change protected.kt.", "create_or_update_file", buildJsonObject { put("path", "protected.kt") }),
            Triple("Do not delete protected.kt.", "delete_file", buildJsonObject { put("path", "protected.kt") }),
            Triple(
                "Keep issue #7 open.",
                "issue_write",
                buildJsonObject {
                    put("method", "update")
                    put("issue_number", 7)
                    put("state", "closed")
                }
            ),
            Triple("Merge pull request #7 only after CI passes.", "merge_pull_request", buildJsonObject { put("pullNumber", 7) })
        )
        for ((index, case) in cases.withIndex()) {
            val (request, tool, arguments) = case
            val allowed = GitHubTaskIntentScope.withAccepted(GitHubTaskIntent.compile(request)) {
                manager.authorize("github", "run", "restricted-$index", tool, arguments)
            }
            assertFalse(request, allowed)
        }
        coVerify(exactly = 0) { dao.insert(any()) }
        assertTrue(
            withContext(GitHubTaskIntentScope(GitHubTaskIntent.compile("Do not change protected.kt."))) {
                manager.authorize("github", "run", "unrelated-file", "create_or_update_file", buildJsonObject { put("path", "allowed.kt") })
            }
        )
    }

    private fun sourceArguments(action: String? = null): JsonObject = buildJsonObject {
        put("owner", "upstream")
        put("repo", "project")
        put("path", "README.md")
        action?.let { put("action", it) }
    }

    /** The real repository wrappers call the real manager before this transport boundary. */
    private inner class ApprovalBackend(private val tool: String) : PreparableAgentTool {
        override val definition = AgentToolDefinition(
            tool,
            "Configured GitHub tool",
            buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        for (key in listOf("owner", "repo", "path", "action")) put(key, buildJsonObject { put("type", "string") })
                    }
                )
            }
        )
        var dispatched = 0
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = prepareExecution(callId, arguments).invoke()
        override suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult {
            val allowed = manager.authorize("github", "run", callId, tool, arguments, definition.inputSchema)
            return {
                if (allowed) dispatched++
                AgentToolResult(callId, ToolResultContent.Text(if (allowed) "observed" else "denied"), isError = !allowed, dispatched = allowed)
            }
        }
    }
}
