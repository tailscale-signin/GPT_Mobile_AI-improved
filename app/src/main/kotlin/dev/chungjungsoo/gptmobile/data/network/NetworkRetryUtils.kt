package dev.chungjungsoo.gptmobile.data.network

import io.ktor.client.plugins.HttpRequestTimeoutException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Utility for handling transient network errors and retrying operations with exponential backoff and jitter.
 */
object NetworkRetryUtils {

    /**
     * Determines whether an exception indicates a transient failure suitable for retry
     * (e.g. temporary DNS resolution failure, socket timeouts, connection reset).
     */
    fun isTransientNetworkError(throwable: Throwable): Boolean {
        val causes = generateSequence(throwable) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
        if (causes.any { it is Error || it is CancellationException || it is javax.net.ssl.SSLHandshakeException || it is javax.net.ssl.SSLPeerUnverifiedException || it is java.security.cert.CertificateException }) return false
        return causes.any { cause ->
            when (cause) {
                is CancellationException -> false
                is SocketTimeoutException,
                is HttpRequestTimeoutException,
                is ConnectException,
                is UnknownHostException,
                is UnresolvedAddressException,
                is SSLException -> true
                is IOException -> {
                    val message = cause.message?.lowercase() ?: ""
                    message.contains("connection reset") ||
                        message.contains("software caused connection abort") ||
                        message.contains("broken pipe") ||
                        message.contains("unexpected end of stream") ||
                        message.contains("unexpected eof") ||
                        message.contains("timeout")
                }
                else -> false
            }
        }
    }

    /**
     * Executes the given block with retry logic for transient network failures.
     *
     * @param maxRetries Maximum number of retry attempts (default: 2).
     * @param initialDelayMs Initial delay before first retry in milliseconds (default: 500ms).
     * @param maxDelayMs Maximum capped delay between retries (default: 2500ms).
     * @param backoffMultiplier Multiplier for subsequent retries (default: 2.0).
     * @param block Suspend lambda to execute.
     */
    suspend fun <T> withRetry(
        maxRetries: Int = 2,
        initialDelayMs: Long = 500L,
        maxDelayMs: Long = 2500L,
        backoffMultiplier: Double = 2.0,
        onRetry: ((attempt: Int, exception: Throwable) -> Unit)? = null,
        block: suspend () -> T
    ): T {
        var currentAttempt = 0
        var currentDelay = initialDelayMs

        while (true) {
            // A non-suspending block must not dispatch after its caller was cancelled.
            currentCoroutineContext().ensureActive()
            try {
                return block()
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                if (currentAttempt >= maxRetries || !isTransientNetworkError(e)) {
                    throw e
                }
                currentAttempt++
                onRetry?.invoke(currentAttempt, e)
                currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.research.ResearchDispatchScope]?.backoff()

                // Add small jitter (±15%) to prevent thundering herd
                val jitter = (currentDelay * (0.85 + Math.random() * 0.3)).toLong()
                delay(jitter.coerceAtMost(maxDelayMs))
                currentDelay = (currentDelay * backoffMultiplier).toLong().coerceAtMost(maxDelayMs)
            }
        }
    }
}
