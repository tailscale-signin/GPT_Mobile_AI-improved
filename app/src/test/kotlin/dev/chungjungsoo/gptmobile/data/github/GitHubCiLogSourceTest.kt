package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubCiLogSourceTest {
    private val path = "/repos/fixture/project/actions/jobs/17/logs"
    private val binding = "fixture-account|fixture/project|${"a".repeat(40)}|run-7|attempt-2|job-17"
    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun completeSourceAboveGenericCacheLimitDownloadsOnceAndKeepsOriginalDigest() = runTest {
        val secret = "fixture-private-token-123"
        val raw = "x".repeat(3 * 1024 * 1024 + 8192) + "\nAuthorization: Bearer $secret\n##[error]actual failure\n"
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond(raw)
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, secret, GitHubRequestScheduler(), GitHubResponseCache())
            val source = reader.read(path, true, sourceBinding = binding)
            assertTrue(source.complete)
            assertEquals(raw.encodeToByteArray().size, source.bytes)
            assertEquals(digest(raw), source.sourceSha256)
            val view = GitHubCiLogSanitizer.sanitize(source, listOf(secret))
            assertFalse(view.text.contains(secret))
            assertTrue(source.text.contains(secret))
            val args = buildJsonObject {
                put("job_id", 17)
                put("run_id", 7)
                put("run_attempt", 2)
                put("expected_head_sha", "a".repeat(40))
            }
            val first = GitHubCiLogPage.render(view, args)
            val cached = reader.read(path, true, sourceBinding = binding)
            val second = GitHubCiLogPage.render(GitHubCiLogSanitizer.sanitize(cached, listOf(secret)), first["continuation"]!!.jsonObject)
            assertEquals(1, requests)
            assertEquals(source, cached)
            assertEquals(first["source_sha256"], second["source_sha256"])
            assertEquals(first["redacted_ranges"], second["redacted_ranges"])
            assertEquals(JsonPrimitive(raw.encodeToByteArray().size), second["source_bytes_captured"])
            assertTrue(first["diagnostic_excerpts"]!!.jsonArray.any { it.jsonObject["text"]!!.jsonPrimitive.content.contains("actual failure") })
        }
    }

    @Test fun sourceBindingCredentialCacheClearAndExpiryEachRequireTheirOwnAcquisition() = runTest {
        var requests = 0
        var clock = 1000L
        val cache = GitHubResponseCache(now = { clock })
        HttpClient(
            MockEngine {
                requests++
                respond("complete log")
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, "credential-one", GitHubRequestScheduler(), cache)
            reader.read(path, true, sourceBinding = binding)
            reader.read(path, true, sourceBinding = binding)
            assertEquals(1, requests)
            reader.read(path, true, sourceBinding = "$binding-other-attempt")
            assertEquals(2, requests)
            val changedCredential = GitHubCiLogReader(http, "credential-two", GitHubRequestScheduler(), cache)
            changedCredential.read(path, true, sourceBinding = "$binding-other-attempt")
            assertEquals(3, requests)
            cache.clear()
            changedCredential.read(path, true, sourceBinding = "$binding-other-attempt")
            assertEquals(4, requests)
            clock += 300_001
            changedCredential.read(path, true, sourceBinding = "$binding-other-attempt")
            assertEquals(5, requests)
        }
    }

    @Test fun revokedAuthorityBlocksCachedSourceAndRevocationDuringDownloadCannotPopulateCache() = runTest {
        var authorized = true
        var revokeDuringResponse = false
        var requests = 0
        val cache = GitHubResponseCache()
        HttpClient(
            MockEngine {
                requests++
                if (revokeDuringResponse) authorized = false
                respond("complete private log")
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, "credential", GitHubRequestScheduler(), cache, authorizeRead = { check(authorized) { "REVOKED" } })
            reader.read(path, true, sourceBinding = binding)
            authorized = false
            try {
                reader.read(path, true, sourceBinding = binding)
                fail("Cache must not grant source access")
            } catch (error: IllegalStateException) {
                assertEquals("REVOKED", error.message)
            }
            assertEquals(1, requests)
            authorized = true
            revokeDuringResponse = true
            cache.clear()
            try {
                reader.read(path, true, sourceBinding = binding)
                fail("Revocation during acquisition must prevent source delivery")
            } catch (error: IllegalStateException) {
                assertEquals("REVOKED", error.message)
            }
            authorized = true
            revokeDuringResponse = false
            reader.read(path, true, sourceBinding = binding)
            assertEquals(3, requests)
        }
    }

    @Test fun aJoinedReaderMustRecheckItsOwnAuthorityAfterWaiting() = runTest {
        var joiningAllowed = true
        var requests = 0
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cache = GitHubResponseCache()
        val scheduler = GitHubRequestScheduler()
        HttpClient(
            MockEngine {
                requests++
                entered.complete(Unit)
                release.await()
                respond("complete private log")
            }
        ).use { http ->
            val owner = GitHubCiLogReader(http, "credential", scheduler, cache)
            val joining = GitHubCiLogReader(http, "credential", scheduler, cache, authorizeRead = { check(joiningAllowed) { "REVOKED_JOIN" } })
            val original = async { owner.read(path, true, sourceBinding = binding) }
            entered.await()
            val waiting = async { runCatching { joining.read(path, true, sourceBinding = binding) } }
            runCurrent()
            joiningAllowed = false
            release.complete(Unit)
            assertTrue(original.await().complete)
            assertEquals("REVOKED_JOIN", waiting.await().exceptionOrNull()?.message)
            assertEquals(1, requests)
        }
    }

    @Test fun rejectedAuthenticationCannotReuseACompleteLog() = runTest {
        val rejected = AtomicBoolean(false)
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond("complete log")
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, "credential", GitHubRequestScheduler(), GitHubResponseCache(), authenticationRejected = rejected)
            reader.read(path, true)
            rejected.set(true)
            assertTrue(runCatching { reader.read(path, true) }.isFailure)
            assertEquals(1, requests)
        }
    }

    @Test fun redirectedSourceKeepsItsExactBytesAndNeverForwardsCredentialsToStorage() = runTest {
        val raw = "é🙂\n##[error]exact source"
        var apiRequests = 0
        var storageRequests = 0
        HttpClient(
            MockEngine { request ->
                if (request.url.host == "api.github.com") {
                    apiRequests++
                    assertEquals("Bearer fixture-credential", request.headers[HttpHeaders.Authorization])
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://fixture.blob.core.windows.net/log.txt?sig=private"))
                } else {
                    storageRequests++
                    assertEquals(null, request.headers[HttpHeaders.Authorization])
                    respond(raw)
                }
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, "fixture-credential", GitHubRequestScheduler(), GitHubResponseCache())
            val source = reader.read(path, true)
            assertEquals(raw.encodeToByteArray().size, source.bytes)
            assertEquals(digest(raw), source.sourceSha256)
            assertEquals(source, reader.read(path, true))
            assertEquals(1, apiRequests)
            assertEquals(1, storageRequests)
        }
    }

    @Test fun omittedSourceTailIsExplicitAndNeverBecomesACompleteCachedSource() = runTest {
        val raw = "x".repeat(GitHubCiLogReader.MAX_LOG_BYTES + 9)
        var requests = 0
        HttpClient(
            MockEngine {
                requests++
                respond(raw, headers = headersOf(HttpHeaders.ContentLength, raw.length.toString()))
            }
        ).use { http ->
            val reader = GitHubCiLogReader(http, "fixture", GitHubRequestScheduler(), GitHubResponseCache())
            val source = reader.read(path, true)
            assertFalse(source.complete)
            assertFalse(source.transportComplete)
            assertEquals(GitHubCiLogReader.MAX_LOG_BYTES, source.bytes)
            assertEquals(raw.length.toLong(), source.sourceBytes)
            val page = GitHubCiLogPage.render(source, buildJsonObject { put("job_id", 17) }, byteBudget = 1024)
            assertEquals(JsonPrimitive(false), page["model_delivery_complete"])
            assertEquals(JsonPrimitive(raw.length), page["omitted_ranges"]!!.jsonArray.single().jsonObject["end_byte"])
            reader.read(path, true)
            assertEquals(2, requests)
        }
    }
}
