package dev.chungjungsoo.gptmobile.data.network

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadinessHttpTraceLoopbackTest {
    @Test fun realCompletedHttpExchangeRecordsBytesWithoutTreatingAnErrorResponseAsInferenceSuccess() {
        val seenBody = AtomicReference<String>()
        val seenInternalHeader = AtomicReference<String>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { exchange ->
            seenInternalHeader.set(exchange.requestHeaders.getFirst(ReadinessHttpTrace.HEADER))
            seenBody.set(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            exchange.sendResponseHeaders(503, 2)
            exchange.responseBody.use { it.write("no".toByteArray()) }
            exchange.close()
        }
        server.start()
        val client = client()
        try {
            val trace = HttpAttemptTrace { _, _ -> }
            val completed = mutableListOf<Boolean>()
            trace.onCompletion { successful, _ -> completed += successful }
            val body = "private fixture body"
            val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/")
                .header(ReadinessHttpTrace.HEADER, ReadinessHttpTrace.register(trace)).post(body.toRequestBody()).build()
            client.newCall(request).execute().use { response ->
                assertEquals(503, response.code)
                assertEquals("no", response.body.string())
            }
            assertEquals(body, seenBody.get())
            assertEquals(null, seenInternalHeader.get())
            assertEquals(listOf(true), completed)
            assertEquals(body.toByteArray().size.toLong(), trace.evidence().requestBodyBytes)
            assertTrue(trace.evidence().responseHeadersObserved)
            assertFalse(trace.evidence().diagnosticFields().containsKey("remote_acceptance"))
            assertFalse(trace.evidence().diagnosticFields().toString().contains("private"))
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    @Test fun responseTimeoutRetainsTheCompletedWriteWithoutClaimingResponseHeaders() {
        val received = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            received.countDown()
            release.await(5, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        val client = client().newBuilder().readTimeout(500, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build()
        try {
            val trace = HttpAttemptTrace { _, _ -> }
            val completed = mutableListOf<Boolean>()
            trace.onCompletion { successful, _ -> completed += successful }
            val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/")
                .header(ReadinessHttpTrace.HEADER, ReadinessHttpTrace.register(trace)).post("hello".toRequestBody()).build()
            val failure = runCatching { client.newCall(request).execute().use { it.body.string() } }.exceptionOrNull()
            assertTrue(received.await(2, TimeUnit.SECONDS))
            assertTrue(failure is java.net.SocketTimeoutException)
            assertEquals(listOf(false), completed)
            assertEquals(5L, trace.evidence().requestBodyBytes)
            assertTrue(trace.evidence().requestBodyCompleted)
            assertFalse(trace.evidence().responseHeadersObserved)
            assertFalse(trace.provenUnsent)
        } finally {
            release.countDown()
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    @Test fun acceptedResponseWithAnInterruptedBodyPreservesItsDistinctBoundaryAndPartialOutput() {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { exchange ->
            exchange.requestBody.readBytes()
            exchange.sendResponseHeaders(200, 100)
            exchange.responseBody.write("hi".toByteArray())
            exchange.responseBody.flush()
            runCatching { exchange.responseBody.close() }
            exchange.close()
        }
        server.start()
        val client = client().newBuilder().readTimeout(2, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
        try {
            val trace = HttpAttemptTrace { _, _ -> }
            val completed = mutableListOf<Boolean>()
            trace.onCompletion { successful, _ -> completed += successful }
            var status: Int? = null
            var partial = ""
            val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/")
                .header(ReadinessHttpTrace.HEADER, ReadinessHttpTrace.register(trace)).post("hello".toRequestBody()).build()
            val failure = runCatching {
                client.newCall(request).execute().use { response ->
                    status = response.code
                    partial = response.body.source().readUtf8(2)
                    response.body.source().readUtf8()
                }
            }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertEquals("hi", partial)
            assertEquals(listOf(false), completed)
            val details = providerTransportFailureDetails(
                null, requireNotNull(failure), ProviderResponseTiming(httpStatus = status),
                true, partial.isNotEmpty(), partial.isNotEmpty(), false, false, false, trace.evidence()
            )
            assertEquals(JsonPrimitive(true), details["http_response_headers_observed"])
            assertEquals(JsonPrimitive("YES"), details["remote_acceptance"])
            assertEquals(JsonPrimitive(true), details["partial_output_preserved"])
            assertEquals(JsonPrimitive(false), details["generation_completed"])
            assertEquals(JsonPrimitive(false), details["request_replay_allowed"])
        } finally {
            server.stop(0)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
        }
    }

    private fun client() = OkHttpClient.Builder().eventListenerFactory(ReadinessHttpTrace.listener).addInterceptor(ReadinessHttpTrace.stripHeader).build()
}
