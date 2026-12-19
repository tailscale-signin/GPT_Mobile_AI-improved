package dev.chungjungsoo.gptmobile.data.network

import dev.chungjungsoo.gptmobile.data.model.EndpointLocality
import dev.chungjungsoo.gptmobile.data.model.endpointLocality
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ConnectionHealth {
    DNS_FAILED,
    DNS_RECOVERY,
    ROUTE_UNAVAILABLE,
    CONNECTION_REFUSED,
    AUTHENTICATION_FAILED,
    TLS_FAILED,
    CONNECT_TIMEOUT,
    HTTP_ERROR,
    MCP_HANDSHAKE_FAILED,
    STREAM_INTERRUPTED,
    STREAM_IDLE_TIMEOUT,
    REQUEST_TIMEOUT,
    HEALTHY,
    UNKNOWN
}

/** DNS is host scoped; TCP/protocol failures are endpoint scoped. TCP alone is never MCP health. */
internal object LocalServiceHealth {
    private data class State(val health: ConnectionHealth, val failures: Int, val until: Long, val observedAt: Long, val networkEpoch: Long, val source: LocalServiceProbeIdentity, val scope: String)
    private val states = ConcurrentHashMap<String, State>()
    private val epoch = AtomicLong()
    private val reachability = LocalReachabilityProbes()
    val networkEpoch: Long get() = epoch.get()
    private fun now() = System.nanoTime() / 1_000_000
    private fun endpoint(url: String): URI? = runCatching { URI(url) }.getOrNull()?.takeIf { it.host != null }
    private fun port(uri: URI) = if (uri.port >= 0) {
        uri.port
    } else if (uri.scheme.equals("https", ignoreCase = true)) {
        443
    } else {
        80
    }
    private fun key(uri: URI) = "${uri.scheme.lowercase()}://${uri.host.lowercase().removeSuffix(".")}:${port(uri)}${uri.path.orEmpty()}"
    private fun transportKey(uri: URI) = "tcp:${uri.scheme.lowercase()}://${uri.host.lowercase().removeSuffix(".")}:${port(uri)}"
    private fun dnsKey(uri: URI) = "dns:${uri.host.lowercase().removeSuffix(".")}"
    private fun keys(uri: URI) = listOf(key(uri), transportKey(uri), dnsKey(uri))

    fun networkChanged() {
        epoch.incrementAndGet()
        reachability.invalidate()
        states.clear()
        dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.reset()
    }

    fun requireLocalAvailable(url: String, requested: LocalServiceProbeIdentity? = null) {
        if (endpointLocality(url) != EndpointLocality.EXTERNAL) requireAvailable(url, requested)
    }

    fun recordLocalFailure(url: String, failure: Throwable, source: LocalServiceProbeIdentity? = null) {
        if (endpointLocality(url) == EndpointLocality.EXTERNAL || failure is kotlinx.coroutines.CancellationException) return
        if (classify(failure) in setOf(ConnectionHealth.DNS_FAILED, ConnectionHealth.ROUTE_UNAVAILABLE, ConnectionHealth.CONNECTION_REFUSED, ConnectionHealth.CONNECT_TIMEOUT, ConnectionHealth.STREAM_INTERRUPTED, ConnectionHealth.STREAM_IDLE_TIMEOUT)) recordFailure(url, failure, source)
    }

    fun recordLocalHandshakeSuccess(url: String) {
        if (endpointLocality(url) != EndpointLocality.EXTERNAL) recordHandshakeSuccess(url)
    }

    fun requireAvailable(url: String, requested: LocalServiceProbeIdentity? = null) {
        if (endpointLocality(url) == EndpointLocality.EXTERNAL && !dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.available(endpoint(url)?.host)) throw IOException("DNS_RECOVERY: correlated public DNS failures; retry after network recovery")
        val uri = endpoint(url) ?: return
        val time = now()
        val cooling = keys(uri).mapNotNull(states::get).filter { it.networkEpoch == networkEpoch && it.until > time }.maxByOrNull { it.until }
        if (cooling != null) {
            throw LocalServiceUnavailableException(
                cooling.health,
                "${uri.host}:${port(uri)}",
                cooling.until - time,
                cooldown = LocalServiceCooldownObservation(cooling.source, cooling.scope, cooling.networkEpoch, time - cooling.observedAt, cooling.until - time, requested)
            )
        }
    }

    fun retryAfterMillis(url: String): Long {
        val uri = endpoint(url) ?: return 0
        return keys(uri).mapNotNull(states::get).maxOfOrNull { (it.until - now()).coerceAtLeast(0) } ?: 0
    }

    fun health(url: String): ConnectionHealth {
        val uri = endpoint(url) ?: return ConnectionHealth.UNKNOWN
        return states[dnsKey(uri)]?.takeIf { it.until > now() }?.health
            ?: states[transportKey(uri)]?.takeIf { it.until > now() }?.health
            ?: states[key(uri)]?.health
            ?: states[transportKey(uri)]?.health
            ?: ConnectionHealth.UNKNOWN
    }

    fun checkAgain(url: String) {
        val uri = endpoint(url) ?: return
        keys(uri).forEach(states::remove)
        reachability.invalidate()
    }

    fun recordHandshakeSuccess(url: String) {
        val uri = endpoint(url) ?: return
        trim()
        states.remove(dnsKey(uri))
        states.remove(transportKey(uri))
        states[key(uri)] = State(ConnectionHealth.HEALTHY, 0, 0, now(), networkEpoch, LocalServiceProbeIdentity.unknown(url), "ENDPOINT")
        dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.success(uri.host)
    }

    fun classify(failure: Throwable): ConnectionHealth {
        if (failure is LocalServiceUnavailableException) return failure.health
        val causes = generateSequence(failure) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        if (causes.any { it is kotlinx.coroutines.CancellationException }) return ConnectionHealth.UNKNOWN
        causes.filterIsInstance<LocalServiceUnavailableException>().firstOrNull()?.let { return it.health }
        val message = causes.joinToString { it.message.orEmpty().take(512) }.lowercase()
        return when {
            causes.any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException } -> ConnectionHealth.TLS_FAILED
            causes.any { it is java.net.UnknownHostException || it is java.nio.channels.UnresolvedAddressException } -> ConnectionHealth.DNS_FAILED
            "dns_recovery" in message -> ConnectionHealth.DNS_RECOVERY
            "mcp_stream_idle_timeout" in message -> ConnectionHealth.STREAM_IDLE_TIMEOUT
            "mcp_request_timeout" in message || causes.any { it.javaClass.simpleName == "HttpRequestTimeoutException" } -> ConnectionHealth.REQUEST_TIMEOUT
            "mcp_initialization_timeout" in message -> ConnectionHealth.MCP_HANDSHAKE_FAILED
            "read timed out" in message || "socket timeout has expired" in message -> ConnectionHealth.STREAM_IDLE_TIMEOUT
            causes.any { it is java.net.NoRouteToHostException } -> ConnectionHealth.ROUTE_UNAVAILABLE
            causes.any { it is java.net.SocketTimeoutException || it.javaClass.simpleName == "ConnectTimeoutException" } || "timed out" in message -> ConnectionHealth.CONNECT_TIMEOUT
            causes.any { it is ConnectException } && ("refused" in message || "econnrefused" in message) -> ConnectionHealth.CONNECTION_REFUSED
            causes.any { it is ConnectException } -> ConnectionHealth.ROUTE_UNAVAILABLE
            Regex("\\b(?:401|403)\\b").containsMatchIn(message) && ("http" in message || "unauthoriz" in message || "forbidden" in message) -> ConnectionHealth.AUTHENTICATION_FAILED
            "mcp version" in message || "initializ" in message || "handshake" in message -> ConnectionHealth.MCP_HANDSHAKE_FAILED
            causes.any { it is java.io.EOFException } || listOf("connection abort", "connection reset", "connection closed before response arrived", "broken pipe", "unexpected end", "socket closed").any { it in message } -> ConnectionHealth.STREAM_INTERRUPTED
            "http" in message || causes.any { it.javaClass.simpleName in setOf("ModernMcpError", "StreamableHttpError") } -> ConnectionHealth.HTTP_ERROR
            listOf("stream", "unexpected end", "connection reset", "connection abort", "broken pipe", "socket closed").any { it in message } -> ConnectionHealth.STREAM_INTERRUPTED
            else -> ConnectionHealth.UNKNOWN
        }
    }

    fun recordFailure(url: String, failure: Throwable, source: LocalServiceProbeIdentity? = null) {
        if (source != null && source.networkEpoch != networkEpoch) return
        val causes = generateSequence(failure) { it.cause?.takeUnless { cause -> cause === it } }.take(8)
        // A denied preflight/cooldown is not another physical connection attempt,
        // including when an SDK or gateway layer wraps the original exception.
        if (failure.isLocalPrivacyPolicyRejection() || causes.any { it is kotlinx.coroutines.CancellationException || it is LocalServiceUnavailableException }) return
        val uri = endpoint(url) ?: return
        val health = classify(failure)
        if (endpointLocality(url) == EndpointLocality.EXTERNAL) dev.chungjungsoo.gptmobile.data.research.academic.ResearchConnectivityGate.shared.failed(uri.host, failure)
        if (health == ConnectionHealth.DNS_RECOVERY) return
        // A failed TCP connection applies to the service origin, including its
        // /gateway and /v1/gateway aliases. Protocol/auth failures remain path scoped.
        val scope = when (health) {
            ConnectionHealth.DNS_FAILED -> dnsKey(uri)
            ConnectionHealth.ROUTE_UNAVAILABLE, ConnectionHealth.CONNECTION_REFUSED, ConnectionHealth.CONNECT_TIMEOUT -> transportKey(uri)
            else -> key(uri)
        }
        trim()
        val count = ((states[scope]?.failures ?: 0) + 1).coerceAtMost(8)
        val delay = (1_000L shl count.coerceAtMost(5)) + kotlin.random.Random.nextLong(0, 1000)
        val observedAt = now()
        val scopeKind = when (scope) {
            dnsKey(uri) -> "DNS_HOST"
            transportKey(uri) -> "TCP_ORIGIN"
            else -> "ENDPOINT"
        }
        states[scope] = State(health, count, observedAt + delay, observedAt, networkEpoch, source ?: LocalServiceProbeIdentity.unknown(url), scopeKind)
    }

    private fun trim() {
        if (states.size >= 128) states.keys.firstOrNull()?.let(states::remove)
    }

    suspend fun probe(url: String, bypassRecovery: Boolean = false) = withContext(Dispatchers.IO) {
        if (endpointLocality(url) == EndpointLocality.EXTERNAL) return@withContext
        val uri = endpoint(url) ?: return@withContext
        if (bypassRecovery) reachability.invalidate() else requireAvailable(url)
        try {
            val generation = networkEpoch
            val observed = reachability.probe("$generation|${transportKey(uri)}") {
                // A queued caller sees the first attempt's cooldown instead of opening another socket.
                if (!bypassRecovery) requireAvailable(url)
                try {
                    Socket().use { it.connect(InetSocketAddress(uri.host, port(uri)), 3_000) }
                } catch (failure: IOException) {
                    if (generation != networkEpoch) throw LocalServiceUnavailableException(ConnectionHealth.UNKNOWN, "${uri.host}:${port(uri)}", 0, cause = failure)
                    // Publish the rejection before releasing the shared probe lock.
                    recordFailure(url, failure)
                    throw LocalServiceUnavailableException(classify(failure), "${uri.host}:${port(uri)}", retryAfterMillis(url), cause = failure)
                }
            }
            if (!observed || generation != networkEpoch) {
                throw LocalServiceUnavailableException(ConnectionHealth.UNKNOWN, "${uri.host}:${port(uri)}", 0)
            }
        } catch (failure: IOException) {
            recordFailure(url, failure)
            throw LocalServiceUnavailableException(classify(failure), "${uri.host}:${port(uri)}", retryAfterMillis(url), cause = failure)
        }
    }
}
