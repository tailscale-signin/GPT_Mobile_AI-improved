package dev.chungjungsoo.gptmobile.data.network

import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.util.StringValues
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException

internal class NetworkExchangeDiagnosticsConfig {
    var enabled: () -> Boolean = { false }
    var captureIdentity: () -> Any? = { Unit }
    var record: (Any?, String) -> Unit = { _, _ -> }
    var detailedHeadersEnabled: () -> Boolean = { false }
    var recordHeaders: (Any?, String) -> Unit = { _, _ -> }
    var sensitiveHeader: (String) -> Boolean = { true }
    var nowNanos: () -> Long = System::nanoTime
}

/** One bounded observation through response headers. It never reads or consumes the body. */
internal val NetworkExchangeDiagnostics = createClientPlugin("NetworkExchangeDiagnostics", ::NetworkExchangeDiagnosticsConfig) {
    val enabled = pluginConfig.enabled
    val record = pluginConfig.record
    val captureIdentity = pluginConfig.captureIdentity
    val nowNanos = pluginConfig.nowNanos
    val detailedHeadersEnabled = pluginConfig.detailedHeadersEnabled
    val recordHeaders = pluginConfig.recordHeaders
    val sensitiveHeader = pluginConfig.sensitiveHeader
    on(Send) { request ->
        if (!enabled()) return@on proceed(request)
        val capture = captureIdentity()
        val headersAdmitted = detailedHeadersEnabled()
        val started = nowNanos()
        val exchange = UUID.randomUUID().toString()
        // URL credentials, query/fragment values and arbitrary path identifiers never enter this event.
        val origin = "${request.url.protocol.name}://${request.url.host}:${request.url.port}"
        val path = request.url.build().encodedPath
        val pathDigest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
        val base = "http_exchange · exchange_id=$exchange · method=${request.method.value} · origin=$origin · path_digest=$pathDigest"
        fun observe(fields: String) {
            if (!enabled() || captureIdentity() != capture) return
            val elapsedMs = ((nowNanos() - started).coerceAtLeast(0) / 1_000_000)
            // Diagnostic sinks cannot turn an observed HTTP response into a failed request.
            try {
                record(capture, "$base · headersElapsedMs=$elapsedMs · $fields")
            } catch (_: Exception) {
                // The recorder has its own bounded dropped-record accounting.
            }
        }
        fun observeHeaders(direction: String, headers: StringValues) {
            if (!headersAdmitted || !detailedHeadersEnabled() || !enabled() || captureIdentity() != capture) return
            try {
                val entries = headers.entries()
                val rendered = entries.take(64).joinToString(" · ") { (name, values) ->
                    val value = if (sensitiveHeader(name)) "[redacted]" else values.joinToString(",", limit = 8).take(256)
                    "${name.take(128)}=${value.replace('\r', ' ').replace('\n', ' ')}"
                }
                recordHeaders(capture, "http_headers · exchange_id=$exchange · direction=$direction · headerCount=${entries.size} · truncated=${entries.size > 64} · $rendered")
            } catch (_: Exception) {
                // Optional detail must preserve the request and its original outcome.
            }
        }
        observeHeaders("REQUEST", request.headers.build())
        try {
            val call = proceed(request)
            observeHeaders("RESPONSE", call.response.headers)
            val retry = call.response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
            val bytes = call.response.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
            observe("outcome=RESPONSE_HEADERS · httpStatus=${call.response.status.value} · retryAfterSeconds=${retry ?: "unknown"} · responseBytes=${bytes ?: "unknown"} · bodyCompletion=UNOBSERVED · semanticOutcome=UNINTERPRETED")
            call
        } catch (cancelled: CancellationException) {
            observe("outcome=CANCELLED · httpStatus=unknown · bodyCompletion=UNOBSERVED")
            throw cancelled
        } catch (failure: Exception) {
            observe("outcome=FAILED · httpStatus=unknown · exception=${failure.javaClass.simpleName} · bodyCompletion=UNOBSERVED")
            throw failure
        }
    }
}
