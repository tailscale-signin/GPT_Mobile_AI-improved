package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTemporaryReadClientTest {
    private val origin = "https://auth.example.org"
    private val readArguments = mapOf("owner" to "coder", "repo" to "project", "action" to "get_repository")
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val success = """{"revoked":true,"visibility":"public","result":{"repository":"coder/project","action":"get_repository","name":"project"}}"""

    @Test fun fixedHttpsEndpointReceivesOnlyOnePostAndReturnsOnlyTheProjectedResult() = runBlocking {
        var calls = 0
        HttpClient(
            MockEngine { request ->
                calls++
                assertEquals(HttpMethod.Post, request.method)
                assertEquals("$origin/v2/github/temporary-read", request.url.toString())
                assertNull(request.headers[HttpHeaders.Authorization])
                assertEquals("no-store", request.headers[HttpHeaders.CacheControl])
                assertEquals(ContentType.Application.Json, request.body.contentType)
                respond(success, headers = json)
            }
        ).use { http ->
            val client = GitHubTemporaryReadClient("$origin/", http)
            assertEquals(
                buildJsonObject {
                    put("repository", "coder/project")
                    put("action", "get_repository")
                    put("name", "project")
                },
                client.read("ghu_example", "1", readArguments)
            )
            assertEquals(1, calls)
        }
    }

    @Test fun unsafeOriginsAndUntrustedCredentialsFailWithoutSending() = runBlocking {
        var calls = 0
        HttpClient(
            MockEngine {
                calls++
                respond(success, headers = json)
            }
        ).use { http ->
            for (unsafe in listOf("", "http://auth.example.org", "$origin/path", "$origin:8080", "$origin?a=b", "$origin#test", "https://name@auth.example.org")) {
                assertTrue(runCatching { GitHubTemporaryReadClient(unsafe, http).read("ghu_example", "1", readArguments) }.isFailure)
            }
            val client = GitHubTemporaryReadClient(origin, http)
            for (unsafe in listOf("github_pat_demo", "ghs_demo", "ghu_bad\nvalue", "")) {
                assertTrue(runCatching { client.read(unsafe, "1", readArguments) }.isFailure)
            }
            assertTrue(runCatching { client.read("ghu_example", "1", readArguments + ("path" to "x".repeat(8192))) }.isFailure)
            assertEquals(0, calls)
        }
    }

    @Test fun missingRevocationVisibilityMismatchOversizeOrCredentialDataAreWithheld() = runBlocking {
        val invalid = listOf(
            success.replace("true", "false"),
            success.replace("true", "\"true\""),
            success.replace("public", "private"),
            success.replace("coder/project", "other/project"),
            success.replace("get_repository", "get_issue"),
            success.replace("\"project\"", "\"ghs_example.token.opaque\""),
            success.replace("\"project\"", "\"ghu_example\""),
            success.replace("name", "accessToken"),
            success.replace("name", "installation_token"),
            success.replace("\"project\"", "\"" + "x".repeat(128 * 1024) + "\""),
            success.dropLast(1),
            success.dropLast(1) + ""","token":"private"}""",
            """{"revoked":true,"visibility":"public","result":null}"""
        )
        for (body in invalid) {
            HttpClient(MockEngine { respond(body, headers = json) }).use { http ->
                val failure = runCatching { GitHubTemporaryReadClient(origin, http).read("ghu_example", "1", readArguments) }.exceptionOrNull()
                assertNotNull(failure)
                assertNoPrivateCause(failure)
                assertFalse(failure?.message.orEmpty().contains("example"))
            }
        }
    }

    @Test fun withheldFieldsAndRelaySignInsNeverReachTheCallerOrErrorText() = runBlocking {
        val invalid = listOf(
            """"temp_clone_token":"opaque"""",
            """"entries":[{"download_url":"https://example.org/path"}]""",
            """"issues":[{"body":"hidden ghu_x here"}]""",
            """"issues":[{"body":"hidden ghu_\u0078 here"}]""",
            """"description":"ghs_example.token.opaque"""",
            """"description":"ghu_another_sign_in""""
        )
        for (fragment in invalid) {
            val body = success.replace(""""name":"project"""", fragment)
            HttpClient(MockEngine { respond(body, headers = json) }).use { http ->
                val failure = runCatching { GitHubTemporaryReadClient(origin, http).read("ghu_x", "1", readArguments) }.exceptionOrNull()
                assertEquals("The temporary GitHub read could not be verified. No repository data was released.", failure?.message)
                assertNoPrivateCause(failure)
            }
        }
    }

    @Test fun credentialShapedRepositoryContentIsReturnedExactly() = runBlocking {
        for (content in listOf("password: String", "provider_credential = opaque", "sk_live_" + "example0000", "postgres://user:opaque@example.org/db", "https://example.org/path?X-Amz-Signature=opaque")) {
            val body = success.replace(""""name":"project"""", """"body":"$content"""")
            HttpClient(MockEngine { respond(body, headers = json) }).use { http ->
                val result = GitHubTemporaryReadClient(origin, http).read("ghu_x", "1", readArguments)
                assertTrue(content, result.toString().contains(content))
            }
        }
    }

    @Test fun safeNestedPullRequestDataRemainsUsableAndEveryRequestUsesFreshTransport() = runBlocking {
        var calls = 0
        var sent: ByteArray? = null
        HttpClient(
            MockEngine { request ->
                calls++
                sent = (request.body as io.ktor.http.content.OutgoingContent.ByteArrayContent).bytes()
                val body = """{"revoked":true,"visibility":"private","result":{"repository":"coder/project","action":"list_pull_requests","pull_requests":[{"number":$calls,"head":{"ref":"release","sha":"abc"}}]}}"""
                respond(body, headers = json)
            }
        ).use { http ->
            val client = GitHubTemporaryReadClient(origin, http)
            val request = readArguments + mapOf("action" to "list_pull_requests", "visibility" to "private")
            repeat(2) { index ->
                val result = client.read("ghu_x", "1", request)
                assertTrue(result.toString().contains("\"number\":${index + 1}"))
                assertTrue(requireNotNull(sent).all { it.toInt() == 0 })
            }
            assertEquals(2, calls)
        }
    }

    @Test fun failureBodiesAndTransportExceptionsStayPrivateAndAreNotRetried() = runBlocking {
        for (status in listOf(HttpStatusCode.TemporaryRedirect, HttpStatusCode.ServiceUnavailable, null)) {
            var calls = 0
            HttpClient(
                MockEngine {
                    calls++
                    if (status == null) throw IOException("ghu_example")
                    respond("ghs_example", status, headersOf(HttpHeaders.Location, "https://untrusted.example.org"))
                }
            ) {
                followRedirects = false
            }.use { http ->
                val failure = runCatching { GitHubTemporaryReadClient(origin, http).read("ghu_example", "1", readArguments) }.exceptionOrNull()
                assertEquals(1, calls)
                assertNotNull(failure)
                assertNoPrivateCause(failure)
                assertFalse(failure?.message.orEmpty().contains("example"))
            }
        }
    }

    /** Coroutine stack-trace recovery may repeat the fixed error; nothing else may be attached. */
    private fun assertNoPrivateCause(failure: Throwable?) = assertEquals(
        setOf("The temporary GitHub read could not be verified. No repository data was released."),
        generateSequence(failure) { it.cause }.map { it.message }.toSet()
    )
}
