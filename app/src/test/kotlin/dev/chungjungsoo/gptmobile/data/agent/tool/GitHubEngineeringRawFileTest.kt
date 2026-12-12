package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubApiOrigins
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubEngineeringRawFileTest {
    private val revision = "a".repeat(40)

    @Test fun largeRawReportRetainsExactUtf8BytesAndUsesTheSelectedOrigin() = runBlocking {
        val body = "{\n  \"description\": \"" + "São Miguel — evidence. ".repeat(65_000) + "\"\n}\n"
        assertTrue(body.toByteArray().size > 1024 * 1024)
        var observed = 0
        val client = client { chain ->
            observed++
            assertEquals("https://git.example.org/api/v3/repos/owner/repo/contents/docs/progress%20report.json?ref=$revision", chain.request().url.toString())
            assertEquals("application/vnd.github.raw+json", chain.request().header("Accept"))
            assertEquals("Bearer raw-large-report-fixture", chain.request().header("Authorization"))
            assertEquals("GET", chain.request().method)
            response(chain, body)
        }
        try {
            val api = GitHubEngineeringApi(client) { "raw-large-report-fixture" }
                .configureOrigins(GitHubApiOrigins.fromEndpoint("https://git.example.org"))
            val actual = api.readRepositoryText("owner", "repo", "docs/progress report.json", revision)
            assertEquals(body, actual)
            assertTrue(MessageDigest.getInstance("SHA-256").digest(body.toByteArray()).contentEquals(MessageDigest.getInstance("SHA-256").digest(actual.toByteArray())))
            assertEquals(1, observed)
        } finally {
            close(client)
        }
    }

    @Test fun invalidRevisionAndEscapingPathsFailBeforeCredentialOrTransportUse() = runBlocking {
        var credentials = 0
        var observed = 0
        val client = client { chain ->
            observed++
            response(chain, "{}")
        }
        try {
            val api = GitHubEngineeringApi(client) {
                credentials++
                "raw-invalid-path-fixture"
            }
            listOf("main", "a".repeat(39), "a".repeat(41), "g".repeat(40)).forEach { ref ->
                assertTrue(runCatching { api.readRepositoryText("owner", "repo", "docs/report.json", ref) }.exceptionOrNull() is IllegalArgumentException)
            }
            listOf("", "/docs/report.json", "../report.json", "docs/../report.json", "docs/./report.json", "docs//report.json", "docs\\report.json", "docs/report\n.json", "a".repeat(1025)).forEach { path ->
                assertTrue(runCatching { api.readRepositoryText("owner", "repo", path, revision) }.exceptionOrNull() is IllegalArgumentException)
            }
            assertEquals(0, credentials)
            assertEquals(0, observed)
        } finally {
            close(client)
        }
    }

    @Test fun rawMediaNeverUsesOrOverwritesTheJsonContentsCache() = runBlocking {
        val source = "{\n  \"record\": 1,  \"note\": \"unaltered bytes\"\n}\n"
        val metadata = "{\"sha\":\"blob\",\"type\":\"file\"}"
        val media = mutableListOf<String?>()
        var jsonRequests = 0
        val client = client { chain ->
            media += chain.request().header("Accept")
            if (chain.request().header("Accept") == "application/vnd.github.raw+json") {
                assertNull(chain.request().header("If-None-Match"))
                response(chain, source, etag = "raw-etag")
            } else {
                jsonRequests++
                if (jsonRequests == 1) {
                    assertNull(chain.request().header("If-None-Match"))
                    response(chain, metadata, etag = "metadata-etag")
                } else {
                    assertEquals("metadata-etag", chain.request().header("If-None-Match"))
                    response(chain, "", code = 304)
                }
            }
        }
        try {
            val api = GitHubEngineeringApi(client) { "raw-cache-isolation-fixture" }
            val path = "/repos/owner/repo/contents/docs/report.json?ref=$revision"
            assertEquals(metadata, api.request(path))
            assertEquals(source, api.readRepositoryText("owner", "repo", "docs/report.json", revision))
            assertEquals(metadata, api.request(path))
            assertEquals(source, api.readRepositoryText("owner", "repo", "docs/report.json", revision))
            assertEquals(listOf("application/vnd.github+json", "application/vnd.github.raw+json", "application/vnd.github+json", "application/vnd.github.raw+json"), media)
        } finally {
            close(client)
        }
    }

    @Test fun rawReadKeepsTheExistingFourMebibyteResponseLimit() = runBlocking {
        var observed = 0
        val client = client { chain ->
            observed++
            response(chain, "x".repeat(4 * 1024 * 1024 + 1))
        }
        try {
            val failure = runCatching {
                GitHubEngineeringApi(client) { "raw-bounded-response-fixture" }
                    .readRepositoryText("owner", "repo", "docs/report.json", revision)
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("GitHub response exceeds inspection budget", failure?.message)
            assertFalse(failure?.message.orEmpty().contains("xxxx"))
            assertEquals(1, observed)
        } finally {
            close(client)
        }
    }

    private fun client(read: (Interceptor.Chain) -> Response) = OkHttpClient.Builder().addInterceptor(read).build()

    private fun response(chain: Interceptor.Chain, body: String, code: Int = 200, etag: String? = null) = Response.Builder()
        .request(chain.request())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code == 304) "Not Modified" else "OK")
        .apply { if (etag != null) header("ETag", etag) }
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private fun close(client: OkHttpClient) {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
