package dev.chungjungsoo.gptmobile.data.github

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.Headers
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.yield

/** [status] is present only when GitHub answered and this client declined to read the oversized body. */
internal class GitHubResponseTooLarge(val status: HttpStatusCode? = null, val headers: Headers = Headers.Empty, val inspectedBytes: Int? = null, private val limitBytes: Int = GITHUB_INSPECTION_BYTES) : IllegalStateException("GITHUB_RESPONSE_TOO_LARGE: response exceeds the ${limitBytes / (1024 * 1024)} MiB inspection limit. Request a smaller page, a file range, or a non-recursive tree. A write response requires reconciliation before retry.") {
    /** No URL, body, credential or arbitrary header values enter diagnostics. */
    fun metadata(observationId: String?, mutation: Boolean): Map<String, Any?> = buildMap {
        put("physicalAttemptId", observationId)
        put("errorCode", "GITHUB_RESPONSE_TOO_LARGE")
        put("httpStatus", status?.value)
        put("inspectionLimitBytes", limitBytes)
        put("declaredBytes", headers["Content-Length"]?.toLongOrNull()?.takeIf { it >= 0 })
        put("inspectedBytes", inspectedBytes)
        put(
            "failedStage",
            when (inspectedBytes) {
                null -> "UNKNOWN"
                0 -> "RESPONSE_HEADERS"
                else -> "RESPONSE_STREAM"
            }
        )
        put("recovery", if (mutation) "RECONCILE_OUTCOME" else "BOUNDED_READ_REQUIRED")
    }
}

internal data class GitHubBoundedResponse(val status: HttpStatusCode, val headers: Headers, private val text: String) {
    // Only the factory sets this on its new instance. Generated copies deliberately lose it.
    private var policyObservation: GitHubPolicyResponseObservation? = null
    var requestEndpoint: String? = null
        private set

    fun bodyAsText(): String = text

    fun policyObservationFor(path: String, method: HttpMethod, expectedUrl: String): GitHubPolicyResponseObservation? =
        policyObservation?.takeIf { it.matchesRequest(path, status.value, method, expectedUrl) }

    companion object {
        fun observed(expectedUrl: String, response: HttpResponse, text: String) = GitHubBoundedResponse(response.status, response.headers, text).also {
            it.policyObservation = GitHubPolicyResponseObservation.capture(expectedUrl, response, text)
            it.requestEndpoint = GitHubReadRetry.safeEndpoint(runCatching { java.net.URI(expectedUrl).rawPath }.getOrNull())
        }
    }
}

/** The streaming statement prevents Ktor from buffering an unbounded body before our limit. */
internal suspend fun HttpClient.githubRequest(url: String, onStatus: (suspend (HttpStatusCode) -> Unit)? = null, block: HttpRequestBuilder.() -> Unit): GitHubBoundedResponse =
    prepareRequest(url, block).execute { response ->
        onStatus?.invoke(response.status)
        val limit = githubInspectionLimit(url)
        if ((response.headers["Content-Length"]?.toLongOrNull() ?: 0) > limit) throw GitHubResponseTooLarge(response.status, response.headers, inspectedBytes = 0, limitBytes = limit)
        val output = ByteArrayOutputStream()
        val channel = response.bodyAsChannel()
        try {
            val buffer = ByteArray(8192)
            while (output.size() <= limit) {
                val count = channel.readAvailable(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
                if (count < 0) break
                if (count == 0) yield() else output.write(buffer, 0, count)
            }
            if (output.size() > limit) throw GitHubResponseTooLarge(response.status, response.headers, inspectedBytes = output.size(), limitBytes = limit)
            GitHubBoundedResponse.observed(url, response, output.toByteArray().decodeToString())
        } finally {
            channel.cancel(null)
        }
    }
