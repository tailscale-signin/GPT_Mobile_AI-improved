package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubGraphQlPaginationRetryTest {
    private fun arguments() = buildJsonObject {
        put("owner", "o")
        put("repo", "r")
        put("page", 1)
        put("per_page", 1)
        put("state", "all")
    }
    private fun page(number: Int, more: Boolean) =
        """{"data":{"repository":{"issues":{"totalCount":2,"pageInfo":{"hasNextPage":$more,"endCursor":"cursor-$number"},"nodes":[{"id":"I_$number","number":$number,"title":"Issue $number","state":"OPEN"}]}}}}"""

    @Test fun aTransientSecondPageResumesItsExactOpaqueCursorWithoutRepeatingTheFirstPage() = runTest {
        val requests = mutableListOf<JsonObject>()
        val http = HttpClient(
            MockEngine { request ->
                val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                requests += body
                when (requests.size) {
                    1 -> respond(page(1, true))
                    2 -> respond("unavailable", HttpStatusCode.ServiceUnavailable, headersOf("Retry-After", "2"))
                    else -> respond(page(2, false))
                }
            }
        )
        try {
            val client = GitHubWorkspaceClient("token", http, rateLimits = GitHubRateLimitManager { 1_800_000_000_125L + testScheduler.currentTime })
            val first = client.execute("list_issues", arguments()).jsonObject
            val continuation = first.getValue("continuation").jsonObject
            val second = client.execute("list_issues", JsonObject(arguments() + continuation)).jsonObject
            assertEquals(3, requests.size)
            assertEquals(JsonNull, requests.first().getValue("variables").jsonObject["after"])
            assertEquals(JsonPrimitive("cursor-1"), requests[1].getValue("variables").jsonObject["after"])
            assertEquals(requests[1], requests[2])
            assertEquals(JsonPrimitive(false), second["has_more"])
            assertEquals(JsonPrimitive(2), second["page"])
            assertEquals(2000L, testScheduler.currentTime)
        } finally {
            http.close()
        }
    }

    @Test fun repeatedTransientFailureStopsAfterTwoRetriesAndPreservesTheOriginalRequest() = runTest {
        val bodies = mutableListOf<String>()
        val http = HttpClient(
            MockEngine { request ->
                bodies += (request.body as TextContent).text
                respond("unavailable", HttpStatusCode.BadGateway)
            }
        )
        try {
            val failure = runCatching { GitHubWorkspaceClient("token", http).execute("list_issues", arguments()) }.exceptionOrNull()
            assertTrue(failure is GitHubReadRetry.HttpFailure)
            assertEquals(502, (failure as GitHubReadRetry.HttpFailure).status)
            assertEquals("/graphql", failure.endpoint)
            assertEquals(3, bodies.size)
            assertEquals(1, bodies.toSet().size)
            assertEquals(3000L, testScheduler.currentTime)
        } finally {
            http.close()
        }
    }

    @Test fun failureEndpointNeverCarriesQueriesFragmentsOrRedirectOrigins() {
        assertEquals("/repos/o/r/actions/runs", GitHubReadRetry.safeEndpoint("/repos/o/r/actions/runs?page=2#fragment"))
        assertEquals(null, GitHubReadRetry.safeEndpoint("https://example.invalid/signed"))
        assertEquals(null, GitHubReadRetry.safeEndpoint("//example.invalid/signed"))
        assertEquals(null, GitHubReadRetry.safeEndpoint("/repos/o/r\ninvalid"))
        assertEquals(null, GitHubReadRetry.safeEndpoint("/" + "x".repeat(512)))
    }

    @Test fun forbiddenAndLongServerCooldownsAreNotRetriedEarly() = runTest {
        for ((status, retryAfter) in listOf(HttpStatusCode.Forbidden to "2", HttpStatusCode.TooManyRequests to "60", HttpStatusCode.ServiceUnavailable to "31")) {
            var attempts = 0
            val http = HttpClient(
                MockEngine {
                    attempts++
                    respond("unavailable", status, headersOf("Retry-After", retryAfter))
                }
            )
            try {
                assertTrue(runCatching { GitHubWorkspaceClient("token", http).execute("list_issues", arguments()) }.isFailure)
                assertEquals(status.toString(), 1, attempts)
                assertEquals(0L, testScheduler.currentTime)
            } finally {
                http.close()
            }
        }
    }

    @Test fun connectionResetRetriesTheReadButCancellationCannotAdvanceIt() = runTest {
        for (cancelled in listOf(false, true)) {
            var attempts = 0
            val http = HttpClient(
                MockEngine {
                    attempts++
                    if (cancelled) throw CancellationException("user cancelled page")
                    if (attempts == 1) throw IOException("connection reset before body")
                    respond(page(1, true))
                }
            )
            try {
                val result = runCatching { GitHubWorkspaceClient("token", http).execute("list_issues", arguments()) }
                if (cancelled) {
                    assertTrue(result.exceptionOrNull() is CancellationException)
                    assertEquals(1, attempts)
                } else {
                    assertTrue(result.isSuccess)
                    assertEquals(2, attempts)
                }
            } finally {
                http.close()
            }
        }
    }

    @Test fun aGraphQlMutationStillHasOneDispatchAfterServerFailureAndReconstruction() = runTest {
        val sha = "a".repeat(40)
        val store = GitHubRepositoryStateStore()
        var mutations = 0
        val http = HttpClient(
            MockEngine { request ->
                if (request.url.encodedPath == "/graphql") {
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    assertTrue((body["query"] as JsonPrimitive).content.startsWith("mutation"))
                    mutations++
                    respond("unavailable", HttpStatusCode.ServiceUnavailable)
                } else {
                    respond("""{"number":7,"node_id":"PR_node","state":"open","draft":true,"head":{"sha":"$sha"}}""")
                }
            }
        )
        val request = buildJsonObject {
            put("owner", "o")
            put("repo", "r")
            put("pull_number", 7)
            put("expected_head_sha", sha)
        }
        try {
            repeat(2) {
                assertTrue(runCatching { GitHubWorkspaceClient("token", http, stateStore = store).execute("mark_ready_for_review", request) }.isFailure)
            }
            assertEquals(1, mutations)
            assertEquals(0L, testScheduler.currentTime)
        } finally {
            http.close()
        }
    }
}
