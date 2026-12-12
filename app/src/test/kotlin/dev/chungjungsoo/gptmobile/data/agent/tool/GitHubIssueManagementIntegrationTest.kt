package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubExecutionBlocked
import dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises app facade/transport wiring in the ordinary app unit-test target. */
class GitHubIssueManagementIntegrationTest {
    @Test fun managementActionsHaveMatchingNativeClassificationAndProjectedSchemas() {
        val definition = GitHubOperationTool.definition("github_issue", "github_issue__selected")
        for ((facade, native) in GitHubIssueManagement.nativeActions) {
            val args = managementArgs(facade)
            val translated = requireNotNull(GitHubOperationTool.nativeArguments("github_issue__selected", args))
            assertEquals(JsonPrimitive(native), translated["action"])
            val projection = requireNotNull(GitHubActionSchema.project(definition, facade))
            assertTrue("$facade schema", ToolArgumentValidator.errors(args, projection.inputSchema).isEmpty())
            assertTrue("$facade validation", GitHubOperationArguments.errors("github_issue", args).isEmpty())
            assertEquals(native in GitHubIssueManagement.reads, GitHubAuthorizationBoundary.isReplayableRead("github_issue__selected", args))
            assertEquals(native in GitHubIssueManagement.writes, native in GitHubWorkspaceClient.writeActions)
            assertEquals(native in GitHubIssueManagement.reads, native in GitHubWorkspaceClient.readActions)
            if (native in GitHubIssueManagement.writes) {
                for (required in GitHubIssueManagement.requiredFields.getValue(facade)) {
                    assertTrue("$facade missing $required", GitHubOperationArguments.errors("github_issue", JsonObject(args - required)).isNotEmpty())
                }
            }
        }
    }

    @Test fun milestoneRequestsDiscoverTheIssueFacade() {
        assertTrue("github_issue" in GitHubOperationTool.taskTools("Create milestone Release 2"))
        assertTrue("github_issue" in GitHubOperationTool.taskTools("List milestones"))
        assertTrue("github_issue" in GitHubOperationTool.taskTools("Remove dependency from issue 7"))
    }

    @Test fun qualifiedMilestoneContinuationKeepsTheSelectedConnectionAndAction() {
        val views = GitHubResultViews()
        val request = buildJsonObject {
            put("action", "milestones")
            put("owner", "o")
            put("repo", "r")
        }
        val native = buildJsonObject {
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", 1)
                            put("number", 1)
                        }
                    )
                )
            )
            put("has_more", true)
            put("complete", false)
            put(
                "continuation",
                buildJsonObject {
                    put("action", "list_milestones")
                    put("owner", "o")
                    put("repo", "r")
                    put("page", 2)
                    put("expected_repository_id", 100)
                }
            )
        }
        val presented = views.present("selected-account:task", "github_issue", "github_issue__selected", AgentToolResult("call", ToolResultContent.Json(native), false), request)
        val data = (presented.content as ToolResultContent.Json).value.jsonObject
        val call = data.getValue("continuation_call").jsonObject
        assertEquals(JsonPrimitive("github_issue__selected"), call["tool"])
        val args = call.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive("milestones"), args["action"])
        assertEquals(JsonPrimitive(2), args["page"])
        assertEquals(JsonPrimitive(100), args["expected_repository_id"])
        assertTrue(GitHubOperationArguments.errors("github_issue", args).isEmpty())
        assertEquals(JsonPrimitive("list_milestones"), GitHubOperationTool.nativeArguments("github_issue__selected", args)?.get("action"))
    }

    @Test fun missingRetainedTaskScopeStopsBeforeTransport() = runBlocking {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond("{}")
            }
        ).use { http ->
            val client = GitHubWorkspaceClient("test-token", http, stateStore = GitHubRepositoryStateStore())
            assertNotNull(runCatching { client.execute("create_milestone", nativeCreate()) }.exceptionOrNull())
            assertEquals(0, requests)
        }
    }

    @Test fun temporaryConversationCannotDispatchManagementWithNominalTaskIds() = runBlocking {
        var requests = 0
        val shared = GitHubRepositoryStateStore()
        HttpClient(
            MockEngine {
                requests++
                respond("{}")
            }
        ).use { http ->
            repeat(2) {
                val client = GitHubWorkspaceClient(
                    "test-token",
                    http,
                    connectionUid = "connection",
                    conversationId = "conversation",
                    taskId = "task",
                    durableIdentity = "account",
                    persistentState = false,
                    stateStore = shared
                )
                assertNotNull(runCatching { client.execute("create_milestone", nativeCreate()) }.exceptionOrNull())
            }
            assertEquals(0, requests)
        }
    }

    @Test fun frozenRepositoryRejectsManagementForAnotherDestination() = runBlocking {
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond("{}")
            }
        ).use { http ->
            val context = GitHubConversationContext("connection", "selected", "repo", "main", "a".repeat(40), "profile")
            val client = client(http, initial = context)
            assertNotNull(runCatching { client.execute("create_milestone", nativeCreate()) }.exceptionOrNull())
            assertEquals(0, requests)
        }
    }

    @Test fun credentialChangeDuringLivePreflightStopsTheMutation() = runBlocking {
        var credential = "first-test-token"
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.method != HttpMethod.Get) writes++
                credential = "changed-test-token"
                respond("""{"id":100,"full_name":"o/r"}""")
            }
        ).use { http ->
            val client = client(http, credential = { credential })
            assertNotNull(runCatching { client.execute("create_milestone", nativeCreate()) }.exceptionOrNull())
            assertEquals(0, writes)
        }
    }

    @Test fun lostNativePostCannotBeRepeatedWithNewDisplayOrExecutionIds() = runBlocking {
        var writes = 0
        HttpClient(
            MockEngine { request ->
                if (request.method == HttpMethod.Post) {
                    writes++
                    throw IOException("Response lost after dispatch")
                }
                respond("""{"id":100,"full_name":"o/r"}""")
            }
        ).use { http ->
            val store = GitHubRepositoryStateStore()
            repeat(3) { index ->
                val args = JsonObject(nativeCreate() + mapOf("execution_id" to JsonPrimitive("changed-$index"), "response_detail" to JsonPrimitive(if (index == 0) "compact" else "full")))
                assertTrue(runCatching { client(http, store).execute("create_milestone", args) }.exceptionOrNull() is GitHubExecutionBlocked)
            }
            assertEquals(1, writes)
        }
    }

    private fun client(http: HttpClient, store: GitHubRepositoryStateStore = GitHubRepositoryStateStore(), initial: GitHubConversationContext? = null, credential: (suspend () -> String)? = null) = GitHubWorkspaceClient(
        "first-test-token", http, connectionUid = "connection", conversationId = "conversation", taskId = "task",
        stateStore = store, durableIdentity = "account", credentialProvider = credential, initialRepositoryContext = initial
    )

    private fun nativeCreate() = buildJsonObject {
        put("owner", "o")
        put("repo", "r")
        put("title", "Release")
        put("expected_repository_id", 100)
    }

    private fun managementArgs(action: String) = buildJsonObject {
        put("action", action)
        val native = GitHubIssueManagement.nativeActions.getValue(action)
        if (native in GitHubIssueManagement.writes) put("expected_repository_id", 4_000_000_000L)
        when (action) {
            "milestone" -> put("milestone_number", 3)
            "dependencies", "dependents" -> put("issue_number", 7)
            "create_milestone" -> put("title", "Release")
            "update_milestone" -> {
                put("milestone_number", 3)
                put("expected_milestone_id", 5_000_000_000L)
                put("expected_updated_at", "2026-12-12T12:00:00Z")
                put("description", "")
            }
            "add_dependency", "remove_dependency" -> {
                put("issue_number", 7)
                put("expected_issue_id", 6_000_000_000L)
                put("expected_updated_at", "2026-12-12T12:00:00Z")
                put("blocking_issue_number", 8)
                put("expected_blocking_issue_id", 7_000_000_000L)
                put("expected_blocking_updated_at", "2026-12-12T12:00:00Z")
                put("expected_dependencies_sha256", "a".repeat(64))
            }
        }
    }
}
