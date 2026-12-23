package dev.chungjungsoo.gptmobile.data.network

import java.io.IOException
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Resilient retry policy and backoff utility for SSE and streaming HTTP LLM endpoints.
 * Automatically backs off on transient errors (HTTP 429 Too Many Requests, 502/503/504 Bad Gateway/Unavailable,
 * and transient socket disconnects) without dropping active chat context.
 */
object ResilientStreamingClient {

    fun providerAllowsRetry(body: String): Boolean {
        val error = runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject)?.get("error") as? kotlinx.serialization.json.JsonObject
        }.getOrNull()
        if (error?.get("retryable") == kotlinx.serialization.json.JsonPrimitive(false)) return false
        return isRetryable(IOException("HTTP 502: $body"))
    }

    data class RetryConfig(
        val maxAttempts: Int = 4,
        val initialDelayMs: Long = 1000L,
        val maxDelayMs: Long = 16000L,
        val backoffFactor: Double = 2.0,
        val jitterRatio: Double = 0.2
    )

    /**
     * Executes a streaming operation with exponential backoff and jitter.
     *
     * @param config Retry limits and timings.
     * @param onRetry Callback invoked prior to each retry attempt with attempt count and delay in ms.
     * @param block The suspendable block performing the streaming request.
     */
    suspend fun <T> executeWithRetry(
        config: RetryConfig = RetryConfig(),
        onRetry: ((attempt: Int, delayMs: Long, reason: Throwable) -> Unit)? = null,
        shouldRetry: () -> Boolean = { true },
        shouldRetryFailure: (Throwable) -> Boolean = { true },
        block: suspend () -> T
    ): T {
        var currentAttempt = 0
        var currentDelay = config.initialDelayMs

        while (true) {
            try {
                return block()
            } catch (e: Throwable) {
                currentAttempt++
                // Retry callbacks can change dispatch uncertainty; unresolved chains and
                // typed terminal failures must not reach either callback.
                val classification = classifyNetworkFailure(e)
                if (!classification.causeChainComplete || classification.kind == NetworkFailureKind.TLS || classification.kind == NetworkFailureKind.CANCELLED) throw e
                val context = kotlinx.coroutines.currentCoroutineContext()
                val durableRateLimit = context[ProviderWaitContext]?.durableRateLimits == true &&
                    generateSequence(e) { it.cause?.takeUnless { cause -> cause === it } }
                        .take(8).filterIsInstance<ProviderHttpFailure>().any { it.status == 429 }
                if (durableRateLimit || context[WorkerRequestBudget] != null || currentAttempt >= config.maxAttempts || !shouldRetryFailure(e) || !shouldRetry() || !isRetryable(e)) {
                    throw e
                }

                // Calculate exponential backoff with jitter
                val jitter = (currentDelay * config.jitterRatio * (Math.random() * 2 - 1)).toLong()
                val http = generateSequence(e) { it.cause?.takeUnless { cause -> cause === it } }.take(8).filterIsInstance<io.ktor.client.plugins.ResponseException>().firstOrNull()
                val rateLimited = http?.response?.status?.value == 429 || e.message.orEmpty().contains("429") || e.message.orEmpty().contains("rate limit", true)
                val typed = generateSequence(e) { it.cause?.takeUnless { cause -> cause === it } }.take(8).filterIsInstance<ProviderHttpFailure>().firstOrNull()
                val retryAfter = typed?.retryAfterMs ?: http?.response?.headers?.get("Retry-After")?.let { ProviderRetryPolicy.retryAfterMillis(it, System.currentTimeMillis()) }
                val networkRecovery = causesNeedNetworkRecovery(e)
                val sleepDuration = if (networkRecovery) {
                    maxOf(1500L * currentAttempt, min(config.maxDelayMs, (currentDelay + jitter).coerceAtLeast(100L)))
                } else if (rateLimited) {
                    maxOf(retryAfter ?: 0, 5_000L * currentAttempt, (currentDelay + jitter).coerceAtLeast(0))
                } else {
                    maxOf(retryAfter ?: 0L, min(config.maxDelayMs, (currentDelay + jitter).coerceAtLeast(100L)))
                }

                onRetry?.invoke(currentAttempt, sleepDuration, e)
                kotlinx.coroutines.currentCoroutineContext()[ProviderWaitContext]?.notifyRemaining?.invoke(sleepDuration)
                delay(sleepDuration)

                currentDelay = (currentDelay * config.backoffFactor).toLong().coerceAtMost(config.maxDelayMs)
            }
        }
    }

    /**
     * Determine if an exception represents a transient network or server fault suitable for automatic retry.
     */
    internal fun causesNeedNetworkRecovery(throwable: Throwable): Boolean = generateSequence(throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(8).any {
        it is java.net.UnknownHostException || it is java.nio.channels.UnresolvedAddressException || it.message.orEmpty().contains("network is unreachable", true)
    }

    fun isRetryable(throwable: Throwable): Boolean {
        // Keep retry admission aligned with the typed, cycle-safe 16-cause report
        // classifier before an outer HTTP status or IOException can authorize replay.
        val classification = classifyNetworkFailure(throwable)
        if (!classification.causeChainComplete || classification.kind == NetworkFailureKind.TLS || classification.kind == NetworkFailureKind.CANCELLED) return false
        if (generateSequence(throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(8).any { it is kotlinx.serialization.SerializationException }) return false

        val causes = generateSequence(throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        // Older gateways wrapped model contract failures as HTTP 502. Replaying
        // those requests restarts the entire budget after the bounded repair.
        if (dev.chungjungsoo.gptmobile.data.network.error.ProviderContractFailure.find(*causes.map { it.message }.toTypedArray()) != null) return false
        // A local command reservation fails before HTTP and has its own bounded database retry.
        // Its storage IOException is not a network fault.
        if (causes.any { it is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayReservationFailure || it is dev.chungjungsoo.gptmobile.data.network.gateway.GatewayTurnRejected }) return false
        if (causes.any { it is ProviderConnectivityPendingException || it.message.orEmpty().contains("LOCAL_SERVICE_UNREACHABLE", true) }) return false
        if (causes.any { it is CancellationException || it is javax.net.ssl.SSLHandshakeException || it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException }) return false
        var current: Throwable? = throwable
        repeat(8) {
            val value = current ?: return false
            if (value is CancellationException) return false
            val message = value.message?.lowercase().orEmpty()
            // Request-shape/auth/permission failures are deterministic. In particular, a
            // provider's REQUEST_INVALID must not be replayed as if it were a network fault.
            // Keep retryable timeout/too-early/rate-limit responses on the transient path.
            val httpStatus = (value as? io.ktor.client.plugins.ResponseException)?.response?.status?.value
                ?: Regex("""\b(?:http\s*)?(\d{3})\b""").find(message)?.groupValues?.get(1)?.toIntOrNull()
            if (httpStatus != null && httpStatus in setOf(408, 425, 429, 500, 502, 503, 504)) return true
            // A known HTTP status outside the transient allow-list is definitive. Do
            // this before the broad IOException fallback so HTTP 501/505 are not retried.
            if (httpStatus != null && httpStatus in 400..599) return false
            val deterministicClientFailure =
                (httpStatus != null && httpStatus in 400..499 && httpStatus !in setOf(408, 425, 429)) ||
                    message.contains("request_invalid") ||
                    message.contains("invalid request") ||
                    message.contains("http 400") ||
                    message.contains("status code 400") ||
                    message.contains("http 401") ||
                    message.contains("http 403") ||
                    message.contains("http 404") ||
                    message.contains("http 501") ||
                    message.contains("status code 501") ||
                    message.contains("http 413") ||
                    message.contains("http 422")
            if (deterministicClientFailure) return false
            if (value is IOException ||
                message.contains("429") ||
                message.contains("rate limit") ||
                message.contains("500") ||
                message.contains("503") ||
                message.contains("502") ||
                message.contains("504") ||
                message.contains("timeout") ||
                message.contains("timed out") ||
                message.contains("unable to resolve host") ||
                message.contains("connection abort") ||
                message.contains("connection closed") ||
                isPrematureConnectionClose(value)
            ) {
                return true
            }
            current = value.cause
        }
        return false
    }

    /**
     * Detects HTTP/TCP disconnects reported by Ktor/OkHttp when a peer closes a
     * streaming response without a clean protocol terminator. Walks the cause
     * chain because engines frequently wrap the underlying IOException.
     */
    fun shouldTreatPrematureCloseAsStreamEnd(receivedPayload: Boolean, throwable: Throwable, completed: Boolean = false): Boolean =
        receivedPayload && completed && isPrematureConnectionClose(throwable)

    fun isPrematureConnectionClose(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        repeat(8) {
            val message = current?.message?.lowercase().orEmpty()
            if (message.contains("prematurely closed") ||
                message.contains("failed to parse http response") ||
                message.contains("unexpected eof") ||
                message.contains("unexpected end of stream") ||
                message.contains("end of stream") ||
                message.contains("stream was reset") ||
                message.contains("connection reset") ||
                message.contains("reset by peer") ||
                message.contains("software caused connection abort") ||
                message.contains("broken pipe")
            ) {
                return true
            }
            current = current?.cause
            if (current == null) return false
        }
        return false
    }
}
