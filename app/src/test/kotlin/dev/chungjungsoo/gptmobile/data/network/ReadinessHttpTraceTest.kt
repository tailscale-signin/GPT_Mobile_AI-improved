package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import java.lang.reflect.Proxy
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadinessHttpTraceTest {
    @Test fun cancellationIsDistinctFromAFailedNetworkAndLateCallbacksCannotOverwriteIt() {
        val cancelled = HttpAttemptTrace { _, _ -> }
        assertNull(cancelled.outcome)
        cancelled.cancelled()
        cancelled.failed(java.io.IOException("closed"))
        cancelled.completed(true)
        assertEquals("CANCELLED", cancelled.outcome)
        val failed = HttpAttemptTrace { _, _ -> }
        failed.failed(java.io.IOException("socket"))
        assertEquals("FAILED", failed.outcome)
        val completed = HttpAttemptTrace { _, _ -> }
        completed.completed(true)
        assertEquals("COMPLETED", completed.outcome)
    }

    @Test fun listenerPreservesProtocolFailureAfterBodyAsObservedTransportWithoutRemoteAcceptance() {
        val trace = HttpAttemptTrace { _, _ -> }
        val ticket = ReadinessHttpTrace.register(trace)
        val request = Request.Builder().url("https://example.com").header(ReadinessHttpTrace.HEADER, ticket).build()
        val call = Proxy.newProxyInstance(Call::class.java.classLoader, arrayOf(Call::class.java)) { _, method, _ ->
            if (method.name == "request") request else null
        } as Call
        val listener = ReadinessHttpTrace.listener.create(call)
        listener.callStart(call)
        listener.requestHeadersStart(call)
        listener.requestBodyStart(call)
        listener.requestBodyEnd(call, 100)
        listener.callFailed(call, javax.net.ssl.SSLProtocolException("private endpoint"))
        assertEquals(HttpAttemptPhase.REQUEST_BODY_COMPLETE, trace.evidence().phase)
        assertTrue(trace.evidence().requestBodyCompleted)
        assertEquals(100L, trace.evidence().requestBodyBytes)
        org.junit.Assert.assertFalse(trace.provenUnsent)
        // A redirect on this same Call starts a new exchange before another handshake fails.
        listener.connectStart(call, java.net.InetSocketAddress("localhost", 443), java.net.Proxy.NO_PROXY)
        listener.secureConnectStart(call)
        assertEquals(HttpAttemptPhase.TLS_HANDSHAKE, trace.evidence().phase)
        org.junit.Assert.assertFalse(trace.evidence().requestBodyCompleted)
        assertNull(trace.evidence().requestBodyBytes)
    }

    @Test fun completionRetainsDnsFailurePhaseAndNotifiesOnlyOnce() {
        val trace = HttpAttemptTrace { _, _ -> }
        val outcomes = mutableListOf<Boolean>()
        trace.onCompletion { successful, elapsed ->
            assertTrue(elapsed >= 0)
            assertEquals(HttpAttemptPhase.DNS_LOOKUP, trace.evidence().phase)
            outcomes += successful
        }
        val request = Request.Builder().url("https://example.com").header(ReadinessHttpTrace.HEADER, ReadinessHttpTrace.register(trace)).build()
        val call = Proxy.newProxyInstance(Call::class.java.classLoader, arrayOf(Call::class.java)) { _, method, _ ->
            if (method.name == "request") request else null
        } as Call
        val listener = ReadinessHttpTrace.listener.create(call)
        listener.callStart(call)
        listener.dnsStart(call, "private.example")
        listener.callFailed(call, java.net.UnknownHostException("private.example"))
        listener.callEnd(call)
        assertEquals(listOf(false), outcomes)
        assertTrue(trace.provenUnsent)
        org.junit.Assert.assertFalse(trace.evidence().diagnosticFields().toString().contains("private"))
    }

    @Test fun internalCorrelationNeverLeavesTheApplicationInterceptor() {
        val events = mutableListOf<RunDiagnosticKind>()
        val ticket = ReadinessHttpTrace.register(
            HttpAttemptTrace { kind, elapsed ->
                assertTrue(elapsed >= 0)
                events += kind
            }
        )
        val original = Request.Builder().url("https://example.com").header(ReadinessHttpTrace.HEADER, ticket).build()
        val call = Proxy.newProxyInstance(Call::class.java.classLoader, arrayOf(Call::class.java)) { _, method, _ ->
            if (method.name == "request") original else null
        } as Call
        val listener = ReadinessHttpTrace.listener.create(call)
        var sent: Request? = null
        val chain = Proxy.newProxyInstance(Interceptor.Chain::class.java.classLoader, arrayOf(Interceptor.Chain::class.java)) { _, method, args ->
            when (method.name) {
                "request" -> original
                "proceed" -> {
                    sent = args[0] as Request
                    Response.Builder().request(requireNotNull(sent)).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
                }
                else -> null
            }
        } as Interceptor.Chain
        listener.callStart(call)
        val response = ReadinessHttpTrace.stripHeader.intercept(chain)
        listener.requestBodyEnd(call, 10)
        listener.responseHeadersEnd(call, response)
        assertNull(sent?.header(ReadinessHttpTrace.HEADER))
        assertEquals(listOf(RunDiagnosticKind.HTTP_CALL_START, RunDiagnosticKind.REQUEST_BODY_END, RunDiagnosticKind.RESPONSE_HEADERS), events)
        // A consumed ticket cannot attach an unrelated later request to this attempt.
        ReadinessHttpTrace.listener.create(call).callStart(call)
        assertEquals(3, events.size)
    }
}
