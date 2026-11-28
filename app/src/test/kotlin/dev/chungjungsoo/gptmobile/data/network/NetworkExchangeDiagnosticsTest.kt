package dev.chungjungsoo.gptmobile.data.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.net.SocketTimeoutException
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkExchangeDiagnosticsTest {
    @Test fun oneBoundedObservationExcludesHeadersCredentialsPathsQueriesAndBody() = runTest {
        val records = mutableListOf<String>()
        val headers = headersOf(*(List(100) { "X-Private-$it" to listOf("secret-$it") } + listOf("Retry-After" to listOf("2"), "Content-Length" to listOf("11"))).toTypedArray())
        HttpClient(MockEngine { respond("answer body", HttpStatusCode.Accepted, headers) }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, message -> records.add(message) }
            }
        }.use { client ->
            assertEquals("answer body", client.get("https://account:password@example.test/private-path?api_key=secret-query#secret-fragment").bodyAsText())
        }
        assertEquals(1, records.size)
        val observation = records.single()
        assertTrue(observation.contains("httpStatus=202"))
        assertTrue(observation.contains("retryAfterSeconds=2"))
        assertTrue(observation.contains("responseBytes=11"))
        assertTrue(observation.contains("bodyCompletion=UNOBSERVED"))
        assertTrue(observation.contains("semanticOutcome=UNINTERPRETED"))
        assertTrue(observation.length < 600)
        for (secret in listOf("account", "password", "private-path", "secret-query", "secret-fragment", "X-Private", "secret-", "answer body")) {
            assertFalse(secret, observation.contains(secret))
        }
    }

    @Test fun httpFailureAndUnknownRetryHeaderDoNotClaimSemanticOrBodyCompletion() = runTest {
        val records = mutableListOf<String>()
        HttpClient(MockEngine { respond("not enrolled", HttpStatusCode.NotFound, headersOf("Retry-After", "untrusted response value")) }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, message -> records.add(message) }
            }
        }.use { client -> assertEquals("not enrolled", client.get("https://example.test/status").bodyAsText()) }
        assertEquals(1, records.size)
        assertTrue(records.single().contains("outcome=RESPONSE_HEADERS · httpStatus=404"))
        assertTrue(records.single().contains("retryAfterSeconds=unknown"))
        assertFalse(records.single().contains("untrusted response value"))
        assertFalse(records.single().contains("outcome=FAILED"))
    }

    @Test fun transportFailureRetainsTheExceptionWithoutItsPotentiallyPrivateMessage() = runTest {
        val records = mutableListOf<String>()
        HttpClient(MockEngine { throw SocketTimeoutException("private request body and endpoint") }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, message -> records.add(message) }
            }
        }.use { client ->
            assertTrue(runCatching { client.get("https://example.test/status") }.exceptionOrNull() is SocketTimeoutException)
        }
        assertEquals(1, records.size)
        assertTrue(records.single().contains("outcome=FAILED"))
        assertTrue(records.single().contains("exception=SocketTimeoutException"))
        assertFalse(records.single().contains("private request body"))
    }

    @Test fun cancellationIsPropagatedAndNeverCountedAsAFailedExchange() = runTest {
        val records = mutableListOf<String>()
        HttpClient(MockEngine { throw CancellationException("private cancellation detail") }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, message -> records.add(message) }
            }
        }.use { client -> assertTrue(runCatching { client.get("https://example.test/status") }.exceptionOrNull() is CancellationException) }
        assertEquals(1, records.size)
        assertTrue(records.single().contains("outcome=CANCELLED"))
        assertFalse(records.single().contains("outcome=FAILED"))
        assertFalse(records.single().contains("private cancellation detail"))
    }

    @Test fun disablingCaptureWhileAwaitingHeadersSuppressesTheLateObservation() = runTest {
        var enabled = true
        val records = mutableListOf<String>()
        HttpClient(
            MockEngine {
                enabled = false
                respond("ok")
            }
        ) {
            install(NetworkExchangeDiagnostics) {
                this.enabled = { enabled }
                record = { _, message -> records.add(message) }
            }
        }.use { it.get("https://example.test/status") }
        assertTrue(records.isEmpty())
    }

    @Test fun enablingCaptureAfterAdmissionDoesNotObserveEarlierWork() = runTest {
        var enabled = false
        val records = mutableListOf<String>()
        HttpClient(
            MockEngine {
                enabled = true
                respond("ok")
            }
        ) {
            install(NetworkExchangeDiagnostics) {
                this.enabled = { enabled }
                record = { _, message -> records.add(message) }
            }
        }.use { it.get("https://example.test/status") }
        assertTrue(records.isEmpty())
    }

    @Test fun aRestartedCaptureCannotReceiveAnEarlierExchange() = runTest {
        var generation = 1L
        val records = mutableListOf<String>()
        HttpClient(
            MockEngine {
                generation++
                respond("ok")
            }
        ) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                captureIdentity = { generation }
                record = { _, message -> records.add(message) }
            }
        }.use { it.get("https://example.test/status") }
        assertTrue(records.isEmpty())
    }

    @Test fun recordingFailureCannotChangeAValidResponse() = runTest {
        HttpClient(MockEngine { respond("ok") }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, _ -> error("Recorder unavailable") }
            }
        }.use { assertEquals("ok", it.get("https://example.test/status").bodyAsText()) }
    }

    @Test fun simultaneousReadsRetainIndependentExchangeIdentities() = runTest {
        val records = Collections.synchronizedList(mutableListOf<String>())
        HttpClient(MockEngine { respond("ok") }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                record = { _, message -> records.add(message) }
            }
        }.use { client ->
            List(16) { async { client.get("https://example.test/same-path").bodyAsText() } }.awaitAll()
        }
        assertEquals(16, records.size)
        assertEquals(16, records.map { it.substringAfter("exchange_id=").substringBefore(" · ") }.toSet().size)
    }

    @Test fun headerSnapshotsAreExplicitBoundedAndExcludeArbitraryValues() = runTest {
        val records = mutableListOf<String>()
        val headers = headersOf(*(listOf("Content-Type" to listOf("text/plain"), "Authorization" to listOf("secret-token")) + List(100) { "X-Private-$it" to listOf("private-$it") }).toTypedArray())
        HttpClient(MockEngine { respond("private body", headers = headers) }) {
            install(NetworkExchangeDiagnostics) {
                enabled = { true }
                detailedHeadersEnabled = { true }
                sensitiveHeader = { !it.equals("Content-Type", ignoreCase = true) }
                recordHeaders = { _, message -> records.add(message) }
            }
        }.use { it.get("https://account:password@example.test/private-path?secret=value") }
        assertEquals(2, records.size)
        val response = records.last()
        assertTrue(response.contains("direction=RESPONSE"))
        assertTrue(response.contains("truncated=true"))
        assertTrue(response.contains("Content-Type=text/plain"))
        assertTrue(response.contains("Authorization=[redacted]"))
        for (secret in listOf("secret-token", "private-0", "private body", "password", "private-path", "secret=value")) {
            assertFalse(secret, records.any { it.contains(secret) })
        }
        assertTrue(response.length < 15_000)
    }

    @Test fun delayedResponseHeadersRequireTheOriginalDetailedCapture() = runTest {
        for (mode in listOf("disable", "restart", "private", "late-enable")) {
            var detail = mode != "late-enable"
            var enabled = true
            var generation = 1L
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val records = mutableListOf<String>()
            HttpClient(
                MockEngine {
                    started.complete(Unit)
                    release.await()
                    respond("ok", headers = headersOf("Content-Type", "text/plain"))
                }
            ) {
                install(NetworkExchangeDiagnostics) {
                    this.enabled = { enabled }
                    captureIdentity = { generation }
                    detailedHeadersEnabled = { detail }
                    recordHeaders = { _, message -> records.add(message) }
                }
            }.use { client ->
                val pending = async { client.get("https://example.test/status").bodyAsText() }
                started.await()
                when (mode) {
                    "disable" -> detail = false
                    "restart" -> {
                        detail = false
                        generation++
                        detail = true
                    }
                    "private" -> {
                        enabled = false
                        generation++
                        enabled = true
                    }
                    "late-enable" -> detail = true
                }
                release.complete(Unit)
                assertEquals("ok", pending.await())
            }
            assertEquals(mode, if (mode == "late-enable") 0 else 1, records.size)
            assertTrue(mode, records.none { it.contains("direction=RESPONSE") })
        }
    }
}
