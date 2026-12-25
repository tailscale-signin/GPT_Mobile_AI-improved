package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.diagnostics.RunDiagnosticKind
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Response

/** The internal header is stripped by an application interceptor before bytes reach any network. */
internal class HttpAttemptTrace(private val record: (RunDiagnosticKind, Long) -> Unit) {
    private val started = System.nanoTime()
    private val callStarted = AtomicBoolean()
    private val connectionOrRequestStarted = AtomicBoolean()
    private val unsentDnsFailure = AtomicBoolean()
    private val cancellation = AtomicBoolean()
    private val terminal = java.util.concurrent.atomic.AtomicReference<String?>()
    val outcome: String? get() = terminal.get()

    @Volatile private var completionObserver: ((Boolean, Long) -> Unit)? = null
    private val transport = HttpAttemptEvidenceCollector()
    val provenUnsent: Boolean get() = callStarted.get() && !connectionOrRequestStarted.get() && unsentDnsFailure.get()

    fun evidence(): HttpAttemptEvidence = transport.snapshot()
    fun phase(phase: HttpAttemptPhase) = transport.phase(phase)
    fun connection(tlsVersion: String?, httpProtocol: String?) = transport.connection(tlsVersion, httpProtocol)

    /** Register before handing the request to OkHttp; callback data never includes a body or URL. */
    fun onCompletion(observer: (Boolean, Long) -> Unit) {
        completionObserver = observer
    }

    fun completed(successful: Boolean, cancelled: Boolean = false) {
        val observation = when {
            successful -> "COMPLETED"
            cancelled -> "CANCELLED"
            else -> "FAILED"
        }
        if (terminal.compareAndSet(null, observation)) runCatching { completionObserver?.invoke(successful, (System.nanoTime() - started) / 1_000_000) }
    }

    fun connectionOrRequestStarted() {
        connectionOrRequestStarted.set(true)
    }

    fun cancelled() = cancellation.set(true)

    fun failed(error: IOException) {
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        var count = 0
        while (current != null && count++ < 16 && seen.add(current)) {
            if (current is UnknownHostException) {
                unsentDnsFailure.set(true)
                break
            }
            current = current.cause
        }
        completed(false, cancellation.get())
    }

    fun mark(kind: RunDiagnosticKind, requestBodyBytes: Long? = null) {
        if (kind == RunDiagnosticKind.HTTP_CALL_START) callStarted.set(true)
        if (kind == RunDiagnosticKind.REQUEST_BODY_END || kind == RunDiagnosticKind.RESPONSE_HEADERS) connectionOrRequestStarted.set(true)
        when (kind) {
            RunDiagnosticKind.HTTP_CALL_START -> phase(HttpAttemptPhase.CALL_STARTED)
            RunDiagnosticKind.REQUEST_BODY_END -> transport.requestBodyCompleted(requestBodyBytes)
            RunDiagnosticKind.RESPONSE_HEADERS -> phase(HttpAttemptPhase.RESPONSE_HEADERS)
            else -> Unit
        }
        runCatching { record(kind, ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0)) }
    }
}

internal object ReadinessHttpTrace {
    const val HEADER = "X-GPTMobile-Internal-Trace"
    private data class Ticket(val trace: HttpAttemptTrace, val at: Long)
    private val tickets = linkedMapOf<String, Ticket>()

    @Synchronized fun register(trace: HttpAttemptTrace): String {
        val now = System.nanoTime()
        tickets.entries.removeAll { now - it.value.at > 3_600_000_000_000L }
        while (tickets.size >= 128) tickets.remove(tickets.keys.first())
        return UUID.randomUUID().toString().also { tickets[it] = Ticket(trace, now) }
    }

    @Synchronized private fun take(id: String?): HttpAttemptTrace? = id?.let { tickets.remove(it)?.trace }
    val stripHeader = Interceptor { chain -> chain.proceed(chain.request().newBuilder().removeHeader(HEADER).build()) }
    val listener = EventListener.Factory { call ->
        val trace = take(call.request().header(HEADER))
        object : EventListener() {
            override fun callStart(call: Call) {
                trace?.mark(RunDiagnosticKind.HTTP_CALL_START)
            }
            override fun dnsStart(call: Call, domainName: String) {
                trace?.phase(HttpAttemptPhase.DNS_LOOKUP)
            }
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                trace?.connectionOrRequestStarted()
                trace?.phase(HttpAttemptPhase.CONNECTING)
            }
            override fun secureConnectStart(call: Call) {
                trace?.phase(HttpAttemptPhase.TLS_HANDSHAKE)
            }
            override fun connectionAcquired(call: Call, connection: Connection) {
                trace?.connectionOrRequestStarted()
                trace?.connection(connection.handshake()?.tlsVersion?.javaName, connection.protocol().toString())
            }
            override fun requestHeadersStart(call: Call) {
                trace?.connectionOrRequestStarted()
                trace?.phase(HttpAttemptPhase.REQUEST_HEADERS)
            }
            override fun requestBodyStart(call: Call) {
                trace?.connectionOrRequestStarted()
                trace?.phase(HttpAttemptPhase.REQUEST_BODY)
            }
            override fun canceled(call: Call) {
                trace?.cancelled()
            }
            override fun callFailed(call: Call, ioe: IOException) {
                trace?.failed(ioe)
            }
            override fun callEnd(call: Call) {
                trace?.completed(true)
            }
            override fun requestBodyEnd(call: Call, byteCount: Long) {
                trace?.mark(RunDiagnosticKind.REQUEST_BODY_END, byteCount)
            }
            override fun responseHeadersEnd(call: Call, response: Response) {
                trace?.mark(RunDiagnosticKind.RESPONSE_HEADERS)
            }
        }
    }
}
