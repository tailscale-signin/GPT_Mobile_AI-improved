package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext
import dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery
import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryContext
import dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOrganizationDiscoveryIntegrationTest {
    private fun json(value: String) = Json.parseToJsonElement(value) as JsonObject

    @Test fun nativeAccountDiscoveryUsesSelectedCredentialAndMakesObservedTargetsAvailable() = runTest {
        val paths = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                paths += request.url.encodedPath
                assertEquals("Bearer selected-token", request.headers[HttpHeaders.Authorization])
                val body = when (request.url.encodedPath) {
                    "/user" -> """{"id":10,"login":"reader"}"""
                    "/orgs/example" -> """{"id":20,"login":"example","type":"Organization"}"""
                    "/orgs/example/repos" -> {
                        assertEquals("all", request.url.parameters["type"])
                        assertEquals("full_name", request.url.parameters["sort"])
                        """[{"id":1,"name":"repo1","full_name":"example/repo1","private":true,"owner":{"id":20,"login":"example"},"permissions":{"pull":true,"push":false}}]"""
                    }
                    "/repos/example/repo1/actions/workflows" -> """{"total_count":0,"workflows":[]}"""
                    else -> error("Unexpected request: ${request.url.encodedPath}")
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
        )
        try {
            val native = GitHubTool(
                "selected-token",
                http,
                repositoryContext = GitHubRepositoryContext("selected", "repository", "main"),
                persistentState = false,
                taskRequest = "List repositories in organization example"
            )
            val context = native.operations().single { it.definition.name == "github_context" }
            val inventory = context.execute("organization", json("""{"action":"organization_repositories","organization":"example"}"""))
            assertFalse(inventory.toString(), inventory.isError)
            assertEquals(listOf("/user", "/orgs/example", "/orgs/example/repos"), paths)
            val observed = native.execute("observed-repository", json("""{"action":"list_workflows","owner":"example","repo":"repo1"}"""))
            assertFalse(observed.toString(), observed.isError)
            assertEquals("/repos/example/repo1/actions/workflows", paths.last())
        } finally {
            http.close()
        }
    }

    @Test fun savedOrganizationQueryRejectsSameAccountCredentialRotationWithoutAnotherRequest() = runTest {
        var selectedToken = "original-token"
        var requests = 0
        val http = HttpClient(
            MockEngine { request ->
                requests++
                val body = when (request.url.encodedPath) {
                    "/user" -> """{"id":10,"login":"reader"}"""
                    "/orgs/example" -> """{"id":20,"login":"example","type":"Organization"}"""
                    "/orgs/example/repos" -> """[{"id":1,"name":"private-repo","full_name":"example/private-repo","private":true,"owner":{"id":20,"login":"example"}}]"""
                    else -> error("Saved queries must not dispatch another remote read")
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
        )
        try {
            val tool = GitHubTool(
                "original-token",
                http,
                connectionUid = "organization-query-connection",
                durableIdentity = "account-10",
                persistentState = false,
                credentialProvider = { selectedToken }
            ).operations().single { it.definition.name == "github_context" }
            val first = tool.execute("capture", json("""{"action":"organization_repositories","organization":"example"}"""))
            assertFalse(first.toString(), first.isError)
            val body = (first.content as ToolResultContent.Json).value.jsonObject
            val choices = (body["recovery_options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() + body.getValue("recovery_call").jsonObject
            val cursor = choices.map { it.getValue("arguments").jsonObject.getValue("view_cursor").jsonPrimitive.content }.maxBy { it.substringAfterLast(':').toInt() }
            val query = buildJsonObject {
                put("view_cursor", cursor)
                put("view_query", json("""{"path":"/items","where":{"/id":1}}"""))
            }
            val authorized = tool.execute("current-query", query)
            assertFalse(authorized.toString(), authorized.isError)
            assertTrue(authorized.content.toString().contains("private-repo"))
            selectedToken = "same-account-narrower-token"
            val rejected = tool.execute("rotated-query", query)
            assertEquals("SAVED_VIEW_AUTHORIZATION_CHANGED", rejected.errorCode)
            assertFalse(rejected.dispatched)
            assertFalse(rejected.content.toString().contains("private-repo"))
            assertEquals(3, requests)
        } finally {
            http.close()
        }
    }

    @Test fun savedCredentialRotationDuringTheFinalResponsePreventsDelivery() = runTest {
        var selectedToken = "original-token"
        val paths = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                paths += request.url.encodedPath
                assertEquals("Bearer original-token", request.headers[HttpHeaders.Authorization])
                val body = when (request.url.encodedPath) {
                    "/user" -> """{"id":10,"login":"reader"}"""
                    "/orgs/example" -> """{"id":20,"login":"example","type":"Organization"}"""
                    "/orgs/example/repos" -> {
                        selectedToken = "rotated-token"
                        """[{"id":1,"name":"private-repo","full_name":"example/private-repo","private":true,"owner":{"id":20,"login":"example"}}]"""
                    }
                    else -> error("Unexpected request: ${request.url.encodedPath}")
                }
                respond(body, headers = headersOf(HttpHeaders.ContentType, "application/json"))
            }
        )
        try {
            val client = GitHubWorkspaceClient("original-token", http, persistentState = false, credentialProvider = { selectedToken })
            val observed = runCatching { client.execute(GitHubOrganizationDiscovery.ACTION, json("""{"organization":"example"}""")) }
            assertTrue(observed.isFailure)
            assertTrue(observed.exceptionOrNull()?.message.orEmpty().contains("connection changed"))
            assertEquals(listOf("/user", "/orgs/example", "/orgs/example/repos"), paths)
        } finally {
            http.close()
        }
    }

    @Test fun organizationDiscoveryCannotWidenARepositoryBoundConversation() = runTest {
        var requests = 0
        val http = HttpClient(
            MockEngine {
                requests++
                error("Repository scope must reject before any request")
            }
        )
        try {
            val scope = GitHubConversationContext("connection", "selected", "repo", "main", "a".repeat(40), "profile")
            val native = GitHubTool("token", http, repositoryScope = scope, persistentState = false, taskRequest = "Inspect the selected repository")
            val result = native.execute("outside", json("""{"action":"list_organization_repositories","organization":"example"}"""))
            assertTrue(result.isError)
            assertFalse(result.dispatched)
            assertEquals("REPOSITORY_SCOPE_MISMATCH", result.errorCode)
            assertEquals(0, requests)
        } finally {
            http.close()
        }
    }

    @Test fun actionProjectionAndAdmissionRetainIdentityBoundContinuationFields() {
        val args = json("""{"action":"organization_repositories","organization":"example","page":2,"per_page":30,"expected_account_id":10,"expected_organization_id":20,"expected_account_binding":"${"a".repeat(64)}"}""")
        val native = requireNotNull(GitHubOperationTool.nativeArguments("github_context", args))
        assertEquals(JsonPrimitive("list_organization_repositories"), native["action"])
        assertTrue(GitHubOperationArguments.errors("github_context", args).isEmpty())
        assertFalse(GitHubOperationArguments.errors("github_context", JsonObject(args - "expected_account_id")).isEmpty())
        assertFalse(GitHubOperationArguments.errors("github_context", JsonObject(args + ("owner" to JsonPrimitive("example")))).isEmpty())
        val schema = requireNotNull(GitHubActionSchema.project(GitHubOperationTool.definition("github_context"), "organization_repositories"))
        val properties = schema.inputSchema["properties"] as JsonObject
        assertTrue(properties.keys.containsAll(listOf("organization", "expected_account_id", "expected_organization_id", "expected_account_binding", "page", "per_page")))
        assertFalse("owner" in properties || "repo" in properties)
        assertEquals(JsonArray(listOf(JsonPrimitive("organization_repositories"))), (properties["action"] as JsonObject)["enum"])
    }
}
