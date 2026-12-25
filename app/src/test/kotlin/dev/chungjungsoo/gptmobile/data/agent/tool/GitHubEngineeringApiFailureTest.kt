package dev.chungjungsoo.gptmobile.data.agent.tool

import android.app.Application
import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import dev.chungjungsoo.gptmobile.data.github.GitHubCooldownActive
import dev.chungjungsoo.gptmobile.data.github.GitHubReadRetry
import dev.chungjungsoo.gptmobile.data.github.GitHubRequestCircuit
import dev.chungjungsoo.gptmobile.data.github.GitHubSessionCaches
import io.ktor.http.Headers
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class GitHubEngineeringApiFailureTest {
    @Test fun graphQlHealthFailuresKeepCoreReadsAvailableAtTheirConfiguredOrigins() = runTest {
        for (origins in listOf(GitHubApiOrigins.GITHUB_COM, GitHubApiOrigins.fromEndpoint("https://git.example/api/v3"))) {
            val credential = "health-routing-${origins.hostIdentity}"
            val calls = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url.toString()
                calls += url
                if (url == origins.graphQl) throw SocketTimeoutException("synthetic health failure")
                assertTrue(url in listOf("${origins.rest}/repos/o/r/issues/17", "${origins.rest}/repos/search/workflow/issues/17"))
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("{}".toResponseBody()).build()
            }.build()
            try {
                val api = GitHubEngineeringApi(client) { credential }.configureOrigins(origins)
                assertTrue(runCatching { api.request("/graphql", "POST", JSONObject().put("query", "mutation { forbidden }")) }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(calls.isEmpty())
                repeat(3) {
                    assertTrue(runCatching { api.pullRequestHealth("search", "workflow", 17) }.exceptionOrNull() is SocketTimeoutException)
                }
                assertEquals("{}", api.request("/repos/o/r/issues/17"))
                assertEquals("{}", api.request("/repos/search/workflow/issues/17"))
                assertEquals(listOf(origins.graphQl, origins.graphQl, origins.graphQl, "${origins.rest}/repos/o/r/issues/17", "${origins.rest}/repos/search/workflow/issues/17"), calls)
                val circuits = GitHubSessionCaches.schedulerForCredential(credential, origins.hostIdentity).metrics().getValue("circuits").jsonObject
                assertEquals("OPEN", circuits.getValue("graphql").jsonObject.getValue("state").jsonPrimitive.content)
                assertEquals("CLOSED", circuits.getValue("core").jsonObject.getValue("state").jsonPrimitive.content)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    /** An inline check wait can prove a live look only when its physical read reaches the tool receipt. */
    @Test fun anInlineObservationReportsItsReadAndOrdinaryRequestsDoNot() = runTest {
        for ((reported, code) in listOf(false to 200, true to 200, true to 404)) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic").body("{}".toResponseBody()).build()
            }.build()
            try {
                val api = GitHubEngineeringApi(client) { "inline-read-$reported-$code" }
                val accounting = dev.chungjungsoo.gptmobile.data.github.GitHubDispatchAccounting(record = {})
                kotlinx.coroutines.withContext(accounting) {
                    runCatching { (if (reported) api.reportingReads() else api).request("/repos/o/r/actions/runs/7") }
                }
                val receipt = accounting.finish(
                    dev.chungjungsoo.gptmobile.data.agent.AgentToolResult("call", dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(kotlinx.serialization.json.buildJsonObject {}), code != 200, dispatched = true),
                    mutation = false
                ).executionReceipt
                assertEquals(if (reported) "1" else "0", receipt?.get("read_requests")?.jsonPrimitive?.content)
                assertEquals("0", receipt?.get("mutation_requests")?.jsonPrimitive?.content)
                assertEquals(if (reported) "LIVE" else "LOCAL", dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceOrigin.classify(true, false, receipt))
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun quotaAdmissionUsesTheEndpointResourceAndKeepsItsExactDeadline() = runTest {
        for (blocked in listOf("search", "graphql", "core")) {
            val credential = "quota-routing-$blocked"
            val now = System.currentTimeMillis()
            val resetSeconds = now / 1000 + 120
            val limits = GitHubSessionCaches.rateLimitsForCredential(credential)
            limits.record(
                Headers.build {
                    append("X-RateLimit-Resource", blocked)
                    append("X-RateLimit-Remaining", "0")
                    append("X-RateLimit-Reset", resetSeconds.toString())
                },
                nowMillis = now
            )
            var calls = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("{}".toResponseBody()).build()
            }.build()
            try {
                val api = GitHubEngineeringApi(client) { credential }
                for (available in listOf("search", "graphql", "core") - blocked) {
                    assertEquals("{}", requestResource(api, available))
                }
                assertEquals(2, calls)
                repeat(4) {
                    val error = runCatching { requestResource(api, blocked) }.exceptionOrNull() as EngineeringApiException
                    assertEquals(429, error.status)
                    assertEquals("GITHUB_PRIMARY_RATE_LIMITED", error.category)
                    assertEquals(resetSeconds * 1000, error.retryAtEpochMs)
                    assertTrue(error.cause is GitHubCooldownActive)
                }
                assertEquals(2, calls)
                val circuit = GitHubSessionCaches.schedulerForCredential(credential).metrics().getValue("circuits").jsonObject.getValue(blocked).jsonObject
                assertEquals("CLOSED", circuit.getValue("state").jsonPrimitive.content)
                assertEquals(0, circuit.getValue("consecutive_transient_failures").jsonPrimitive.int)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun secondaryCooldownStillBlocksEveryResourceWithoutDispatchOrCircuitFailures() = runTest {
        val credential = "shared-secondary-cooldown"
        val now = System.currentTimeMillis()
        GitHubSessionCaches.rateLimitsForCredential(credential).cooldown(120, now)
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody()).build()
        }.build()
        try {
            val api = GitHubEngineeringApi(client) { credential }
            val errors = mutableListOf<EngineeringApiException>()
            for (resource in listOf("core", "graphql", "search")) {
                repeat(4) {
                    errors += runCatching { requestResource(api, resource) }.exceptionOrNull() as EngineeringApiException
                }
            }
            assertEquals(0, calls)
            for (error in errors) {
                assertEquals(429, error.status)
                assertEquals("GITHUB_SECONDARY_RATE_LIMITED", error.category)
                assertEquals(now + 120_000, error.retryAtEpochMs)
            }
            val circuits = GitHubSessionCaches.schedulerForCredential(credential).metrics().getValue("circuits").jsonObject
            for (resource in listOf("core", "graphql", "search")) {
                assertEquals("CLOSED", circuits.getValue(resource).jsonObject.getValue("state").jsonPrimitive.content)
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun deterministicHttpRejectionsAreNotRetriedAndCannotPoisonCoreTransport() = runTest {
        for (status in listOf(403, 404, 422)) {
            val credential = "engineering-rejection-$status"
            var calls = 0
            var rejected = true
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                calls++
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (rejected) status else 200).message("Synthetic response")
                    .body(if (rejected) """{"message":"Resource not accessible by integration"}""".toResponseBody() else "{}".toResponseBody()).build()
            }.build()
            try {
                val api = GitHubEngineeringApi(client) { credential }
                repeat(4) { attempt ->
                    val error = runCatching { GitHubReadRetry.run { api.request("/repos/o/r/issues/17") } }.exceptionOrNull() as EngineeringApiException
                    assertEquals(status, error.status)
                    assertEquals("GitHub API unavailable (HTTP $status; ${error.category})", error.message)
                    assertNull(error.retryAtEpochMs)
                    assertEquals(attempt + 1, calls)
                }
                rejected = false
                assertEquals("{}", api.request("/repos/o/r/issues/17"))
                assertEquals(5, calls)
                val circuit = GitHubSessionCaches.schedulerForCredential(credential).metrics().getValue("circuits").jsonObject.getValue("core").jsonObject
                assertEquals("CLOSED", circuit.getValue("state").jsonPrimitive.content)
                assertEquals(0, circuit.getValue("consecutive_transient_failures").jsonPrimitive.int)
            } finally {
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    @Test fun rejectedAuthenticationIsNotRetriedOrMisreportedAsTransportFailure() = runTest {
        val credential = "engineering-rejected-authentication"
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
                .body("{}".toResponseBody()).build()
        }.build()
        try {
            val api = GitHubEngineeringApi(client) { credential }
            val error = runCatching { GitHubReadRetry.run { api.request("/repos/o/r/issues/17") } }.exceptionOrNull() as EngineeringApiException
            assertEquals(401, error.status)
            assertEquals("AUTH_REQUIRED", error.category)
            assertNull(error.retryAtEpochMs)
            assertTrue(runCatching { api.request("/repos/o/r/issues/17") }.exceptionOrNull() is IllegalStateException)
            assertEquals(1, calls)
            val circuit = GitHubSessionCaches.schedulerForCredential(credential).metrics().getValue("circuits").jsonObject.getValue("core").jsonObject
            assertEquals("CLOSED", circuit.getValue("state").jsonPrimitive.content)
            assertEquals(0, circuit.getValue("consecutive_transient_failures").jsonPrimitive.int)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun transientHttpFailuresStillOpenTheBoundedCoreCircuit() = runTest {
        val credential = "engineering-transient-http"
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("Unavailable")
                .body("{}".toResponseBody()).build()
        }.build()
        try {
            val api = GitHubEngineeringApi(client) { credential }
            repeat(3) {
                val error = runCatching { api.request("/repos/o/r/issues/17") }.exceptionOrNull() as EngineeringApiException
                assertEquals(503, error.status)
                assertEquals("GITHUB_TRANSIENT_SERVER", error.category)
            }
            val cooldown = runCatching { api.request("/repos/o/r/issues/17") }.exceptionOrNull() as GitHubRequestCircuit.Open
            assertTrue(cooldown.retryAfterMs in 1..30_000)
            assertEquals(3, calls)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private suspend fun requestResource(api: GitHubEngineeringApi, resource: String): String = when (resource) {
        "graphql" -> api.pullRequestHealth("search", "workflow", 17)
        "search" -> api.request("/search/issues?q=workflow")
        else -> api.request("/repos/search/workflow/issues/17")
    }

    @Test fun secondaryRateLimitBodyKeepsNativeWatcherRecoverableWithoutLeakingBodyText() = runTest {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            assertEquals("api.github.com", chain.request().url.host)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                .header("X-RateLimit-Remaining", "4999")
                .body("""{"message":"You have exceeded a secondary rate limit","private":"sensitive-marker"}""".toResponseBody()).build()
        }.build()
        try {
            val error = runCatching { GitHubEngineeringApi(client) { "token" }.request("/repos/o/r/pulls/42") }.exceptionOrNull() as EngineeringApiException
            assertEquals("GITHUB_SECONDARY_RATE_LIMITED", error.category)
            assertNotNull(error.retryAtEpochMs)
            assertTrue(error.retryAtEpochMs!! >= System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(55))
            assertFalse(error.message.orEmpty().contains("sensitive-marker"))
            assertEquals(1, calls)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun permissionDeficitDoesNotUseAnOrdinaryQuotaResetAsRetryAuthorization() = runTest {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                .header("X-RateLimit-Remaining", "4999").header("X-RateLimit-Reset", "9999999999")
                .body("""{"message":"Resource not accessible by integration"}""".toResponseBody()).build()
        }.build()
        try {
            val error = runCatching { GitHubEngineeringApi(client) { "token" }.request("/repos/o/r/pulls/42") }.exceptionOrNull() as EngineeringApiException
            assertEquals("GITHUB_ENDPOINT_PERMISSION_REQUIRED", error.category)
            assertNull(error.retryAtEpochMs)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
