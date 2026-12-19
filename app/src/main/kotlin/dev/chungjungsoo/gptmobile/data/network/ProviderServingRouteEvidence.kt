package dev.chungjungsoo.gptmobile.data.network

import java.net.URI
import java.security.MessageDigest
import kotlinx.serialization.Serializable

@Serializable
enum class ProviderServingRouteStatus { UNKNOWN, OBSERVED, CONFLICTING, INVALID }

/** A bounded response observation, never a configured provider preference or hidden model revision. */
@Serializable
data class ProviderServingRouteEvidence(
    val status: ProviderServingRouteStatus,
    val servingProvider: String?,
    val responseIdHash: String?,
    val source: String = OPENROUTER_SERVING_ROUTE_SOURCE
)

internal const val OPENROUTER_SERVING_ROUTE_SOURCE = "openrouter.chat.response.provider.v1"

internal fun validServingProvider(value: String?): Boolean =
    value != null &&
        value.length in 1..128 &&
        value == value.trim() &&
        value.any(Char::isLetterOrDigit) &&
        value.all { it.isLetterOrDigit() || it in " ._:/()+-" }

/** The documented top-level provider field belongs to this response endpoint, not arbitrary compatible servers. */
internal fun observedOpenRouterChatEndpoint(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme == "https" &&
        uri.host.equals("openrouter.ai", true) &&
        uri.userInfo == null &&
        uri.port in setOf(-1, 443) &&
        uri.path.trimEnd('/') == "/api/v1/chat/completions" &&
        uri.fragment == null
}.getOrDefault(false)

/** One collector per physical response. An absent later SSE field cannot erase a prior contradiction. */
internal class ProviderServingRouteCollector {
    private var responseId: String? = null
    private var responseHash: String? = null
    private var provider: String? = null
    private var conflict = false
    private var invalid = false
    private var observed = false

    fun observe(responseUrl: String, httpStatus: Int?, id: String?, servingProvider: String?) {
        if (httpStatus !in 200..299 || !observedOpenRouterChatEndpoint(responseUrl)) return
        if (id != null) {
            val safe = safeProviderRequestIdentity(id)
            invalid = invalid || safe == null
            if (safe != null) {
                conflict = conflict || responseId?.let { it != safe } == true
                if (responseId == null) {
                    responseId = safe
                    responseHash = providerObservationHash(safe)
                }
            }
        }
        if (servingProvider != null) {
            observed = true
            invalid = invalid || !validServingProvider(servingProvider)
            if (validServingProvider(servingProvider)) {
                conflict = conflict || provider?.let { it != servingProvider } == true
                provider = provider ?: servingProvider
            }
        }
    }

    fun snapshot(): ProviderServingRouteEvidence? {
        if (!observed) return null
        val status = when {
            invalid -> ProviderServingRouteStatus.INVALID
            conflict -> ProviderServingRouteStatus.CONFLICTING
            provider != null && responseId != null -> ProviderServingRouteStatus.OBSERVED
            else -> ProviderServingRouteStatus.UNKNOWN
        }
        return ProviderServingRouteEvidence(status, provider, responseHash)
    }
}

internal fun providerObservationHash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
