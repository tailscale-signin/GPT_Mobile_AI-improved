package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubImmutableDiffTransportTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val arguments = buildJsonObject {
        put("owner", "owner")
        put("repo", "repo")
        put("base", base)
        put("head", head)
        put("per_page", 10)
    }
    private val response = """{"status":"ahead","ahead_by":1,"behind_by":0,"total_commits":1,"files":[{"filename":"App.kt","patch":"@@ -1 +1 @@\n-old\n+new"}],"commits":[]}"""

    @Test fun exactComparisonSurvivesClientAndStoreRestartWhileLiveVerificationStillDispatches() = runBlocking {
        val directory = Files.createTempDirectory("diff-transport").toFile()
        var reads = 0
        val http = HttpClient(
            MockEngine { request ->
                assertEquals("/repos/owner/repo/compare/$base...$head", request.url.encodedPath)
                reads++
                respond(response)
            }
        )
        try {
            fun client() = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = GitHubRepositoryStateStore(directory))
            val first = client().execute("compare_refs", arguments)
            assertEquals(first, client().execute("compare_refs", arguments))
            assertEquals(1, reads)
            assertEquals(first, withContext(GitHubDispatchAccounting(forceLiveReads = true, record = {})) { client().execute("compare_refs", arguments) })
            assertEquals(2, reads)
            client().execute("compare_refs", JsonObject(arguments + ("page" to JsonPrimitive(2))))
            assertEquals(3, reads)
        } finally {
            http.close()
            directory.deleteRecursively()
        }
    }

    @Test fun revokedAuthorityAndCacheOptOutCannotConsumePersistedDiffs() = runBlocking {
        val store = GitHubRepositoryStateStore()
        var reads = 0
        val http = HttpClient(
            MockEngine {
                reads++
                respond(response)
            }
        )
        try {
            GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = store).execute("compare_refs", arguments)
            val denied = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = store, credentialProvider = { error("GitHub connection disabled") })
            assertTrue(runCatching { denied.execute("compare_refs", arguments) }.exceptionOrNull()?.message.orEmpty().contains("connection disabled"))
            assertEquals(1, reads)
            GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = store, blobCache = false).execute("compare_refs", arguments)
            assertEquals(2, reads)
            GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = store, conditionalReads = false).execute("compare_refs", arguments)
            assertEquals(3, reads)
            GitHubWorkspaceClient("new-credential", http, connectionUid = "connection", stateStore = store).execute("compare_refs", arguments)
            assertEquals(4, reads)
        } finally {
            http.close()
        }
    }

    @Test fun movingRefComparisonsContinueToRevalidateEtags() = runBlocking {
        var reads = 0
        val http = HttpClient(
            MockEngine { request ->
                reads++
                if (reads == 1) {
                    assertEquals(null, request.headers[HttpHeaders.IfNoneMatch])
                    respond(response, headers = headersOf(HttpHeaders.ETag, "comparison-v1"))
                } else {
                    assertEquals("comparison-v1", request.headers[HttpHeaders.IfNoneMatch])
                    respond("", HttpStatusCode.NotModified)
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("credential", http)
            val mutable = JsonObject(arguments + ("base" to JsonPrimitive("main")))
            assertEquals(client.execute("compare_refs", mutable), client.execute("compare_refs", mutable))
            assertEquals(2, reads)
        } finally {
            http.close()
        }
    }

    @Test fun repositoryDenialBlocksPersistedComparisonsUntilAFreshAuthorizedRead() = runBlocking {
        val directory = Files.createTempDirectory("diff-transport-denied").toFile()
        var denied = false
        var reads = 0
        val http = HttpClient(
            MockEngine { request ->
                reads++
                if (denied && request.url.encodedPath.startsWith("/repos/owner/repo/")) {
                    respond("""{"message":"Resource not accessible by integration"}""", HttpStatusCode.Forbidden)
                } else {
                    respond(response)
                }
            }
        )
        try {
            fun client() = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = GitHubRepositoryStateStore(directory))
            val active = client()
            active.execute("compare_refs", arguments)
            val other = JsonObject(arguments + ("repo" to JsonPrimitive("other")))
            client().execute("compare_refs", other)
            denied = true
            assertTrue(
                runCatching {
                    withContext(GitHubDispatchAccounting(forceLiveReads = true, record = {})) { active.execute("list_tags", arguments) }
                }.isFailure
            )
            assertTrue(runCatching { active.execute("compare_refs", arguments) }.isFailure)
            assertTrue(runCatching { client().execute("compare_refs", arguments) }.isFailure)
            assertEquals(5, reads)
            client().execute("compare_refs", other)
            assertEquals(5, reads)
            denied = false
            client().execute("compare_refs", arguments)
            assertEquals(6, reads)
            client().execute("compare_refs", arguments)
            assertEquals(6, reads)
        } finally {
            http.close()
            directory.deleteRecursively()
        }
    }

    @Test fun authenticationDenialOutsideRepositoryPreventsRestartFromRevivingAnyDiff() = runBlocking {
        val directory = Files.createTempDirectory("diff-transport-auth").toFile()
        var denied = false
        var reads = 0
        val http = HttpClient(
            MockEngine {
                reads++
                if (denied) respond("""{"message":"Bad credentials"}""", HttpStatusCode.Unauthorized) else respond(response)
            }
        )
        try {
            fun client() = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = GitHubRepositoryStateStore(directory))
            client().execute("compare_refs", arguments)
            val other = JsonObject(arguments + ("repo" to JsonPrimitive("other")))
            client().execute("compare_refs", other)
            denied = true
            assertTrue(runCatching { client().execute("get_account", buildJsonObject {}) }.isFailure)
            assertTrue(runCatching { client().execute("compare_refs", arguments) }.isFailure)
            assertTrue(runCatching { client().execute("compare_refs", other) }.isFailure)
            assertEquals(5, reads)
            denied = false
            client().execute("compare_refs", arguments)
            client().execute("compare_refs", arguments)
            assertEquals(6, reads)
        } finally {
            http.close()
            directory.deleteRecursively()
        }
    }

    @Test fun graphQlAuthenticationAndAuthorizationDenialsInvalidatePersistedDiffs() = runBlocking {
        for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden)) {
            val store = GitHubRepositoryStateStore()
            var denied = false
            val paths = mutableListOf<String>()
            val http = HttpClient(
                MockEngine { request ->
                    paths += request.url.encodedPath
                    if (denied) respond("""{"message":"Denied"}""", status) else respond(response)
                }
            )
            try {
                fun client() = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = store)
                client().execute("compare_refs", arguments)
                denied = true
                assertTrue(runCatching { client().execute("list_issues", arguments) }.isFailure)
                assertEquals("/graphql", paths.last())
                assertTrue(runCatching { client().execute("compare_refs", arguments) }.isFailure)
                assertEquals(3, paths.size)
            } finally {
                http.close()
            }
        }
    }

    @Test fun observedDenialFencesSurviveOversizedBodiesBeforeResponseMaterialization() = runBlocking {
        for ((action, status, global) in listOf(Triple("compare_refs", HttpStatusCode.Forbidden, false), Triple("get_account", HttpStatusCode.Unauthorized, true), Triple("list_issues", HttpStatusCode.Forbidden, true))) {
            val directory = Files.createTempDirectory("diff-denial-body").toFile()
            var denied = false
            var reads = 0
            val http = HttpClient(
                MockEngine {
                    reads++
                    if (denied) respond("", status, headersOf(HttpHeaders.ContentLength, (5 * 1024 * 1024).toString())) else respond(response)
                }
            )
            try {
                fun client() = GitHubWorkspaceClient("credential", http, connectionUid = "connection", stateStore = GitHubRepositoryStateStore(directory))
                client().execute("compare_refs", arguments)
                val other = JsonObject(arguments + ("repo" to JsonPrimitive("other")))
                client().execute("compare_refs", other)
                denied = true
                val failure = runCatching {
                    withContext(GitHubDispatchAccounting(forceLiveReads = true, record = {})) { client().execute(action, arguments) }
                }.exceptionOrNull()
                assertTrue("$action: $failure", failure is GitHubResponseTooLarge)
                assertTrue(runCatching { client().execute("compare_refs", arguments) }.exceptionOrNull() is GitHubResponseTooLarge)
                assertEquals(4, reads)
                if (global) {
                    assertTrue(runCatching { client().execute("compare_refs", other) }.exceptionOrNull() is GitHubResponseTooLarge)
                    assertEquals(5, reads)
                } else {
                    client().execute("compare_refs", other)
                    assertEquals(4, reads)
                }
            } finally {
                http.close()
                directory.deleteRecursively()
            }
        }
    }
}
