package dev.chungjungsoo.gptmobile.data.network

/** Transport boundary observations only. No endpoint, certificate, address, request or response content. */
internal enum class HttpAttemptPhase { NOT_OBSERVED, CALL_STARTED, DNS_LOOKUP, CONNECTING, TLS_HANDSHAKE, CONNECTION_ACQUIRED, REQUEST_HEADERS, REQUEST_BODY, REQUEST_BODY_COMPLETE, RESPONSE_HEADERS }

internal data class HttpAttemptEvidence(
    val phase: HttpAttemptPhase = HttpAttemptPhase.NOT_OBSERVED,
    val requestBodyCompleted: Boolean = false,
    val connectionReused: Boolean? = null,
    val tlsVersion: String? = null,
    val httpProtocol: String? = null,
    val requestBodyBytes: Long? = null,
    val responseHeadersObserved: Boolean = false
) {
    /** A completed local write is not proof of remote receipt, acceptance or inference. */
    fun diagnosticFields(): Map<String, Any> = buildMap {
        put("http_last_observed_phase", phase.name)
        put("http_request_body_completed", requestBodyCompleted)
        requestBodyBytes?.takeIf { requestBodyCompleted && it >= 0 }?.let { put("http_request_body_bytes", it) }
        put("http_response_headers_observed", responseHeadersObserved)
        connectionReused?.let { put("http_connection_reused", it) }
        tlsVersion?.takeIf { it in HttpAttemptEvidenceCollector.TLS_VERSIONS }?.let { put("http_tls_version", it) }
        httpProtocol?.takeIf { it in HttpAttemptEvidenceCollector.HTTP_PROTOCOLS }?.let { put("http_protocol", it) }
    }
}

/** One collector per physical call. Its current exchange never borrows an earlier redirect's body completion. */
internal class HttpAttemptEvidenceCollector {
    private var evidence = HttpAttemptEvidence()
    private var connecting = false

    @Synchronized fun phase(phase: HttpAttemptPhase) {
        if (phase == HttpAttemptPhase.CALL_STARTED || phase == HttpAttemptPhase.DNS_LOOKUP || phase == HttpAttemptPhase.CONNECTING) {
            connecting = phase == HttpAttemptPhase.CONNECTING
            evidence = HttpAttemptEvidence()
        }
        val newExchange = when (phase) {
            HttpAttemptPhase.CONNECTING, HttpAttemptPhase.TLS_HANDSHAKE, HttpAttemptPhase.REQUEST_HEADERS, HttpAttemptPhase.REQUEST_BODY -> true
            else -> false
        }
        val bodyCompleted = when (phase) {
            HttpAttemptPhase.CONNECTING, HttpAttemptPhase.TLS_HANDSHAKE, HttpAttemptPhase.REQUEST_HEADERS, HttpAttemptPhase.REQUEST_BODY -> false
            HttpAttemptPhase.REQUEST_BODY_COMPLETE -> true
            else -> evidence.requestBodyCompleted
        }
        evidence = evidence.copy(
            phase = phase,
            requestBodyCompleted = bodyCompleted,
            requestBodyBytes = evidence.requestBodyBytes.takeUnless { newExchange || phase == HttpAttemptPhase.REQUEST_BODY_COMPLETE },
            responseHeadersObserved = phase == HttpAttemptPhase.RESPONSE_HEADERS || !newExchange && evidence.responseHeadersObserved
        )
    }

    @Synchronized fun requestBodyCompleted(byteCount: Long?) {
        phase(HttpAttemptPhase.REQUEST_BODY_COMPLETE)
        evidence = evidence.copy(requestBodyBytes = byteCount?.takeIf { it >= 0 })
    }

    @Synchronized fun connection(tlsVersion: String?, httpProtocol: String?) {
        evidence = evidence.copy(
            phase = HttpAttemptPhase.CONNECTION_ACQUIRED,
            requestBodyCompleted = false,
            requestBodyBytes = null,
            responseHeadersObserved = false,
            connectionReused = !connecting,
            tlsVersion = tlsVersion?.takeIf { it in TLS_VERSIONS },
            httpProtocol = httpProtocol?.takeIf { it in HTTP_PROTOCOLS }
        )
        connecting = false
    }

    @Synchronized fun snapshot(): HttpAttemptEvidence = evidence

    companion object {
        val TLS_VERSIONS = setOf("TLSv1", "TLSv1.1", "TLSv1.2", "TLSv1.3", "SSLv3")
        val HTTP_PROTOCOLS = setOf("http/1.0", "http/1.1", "h2", "h2_prior_knowledge", "quic", "h3")
    }
}
