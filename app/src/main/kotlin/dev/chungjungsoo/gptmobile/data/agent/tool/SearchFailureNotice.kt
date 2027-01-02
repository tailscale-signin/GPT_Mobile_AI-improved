package dev.chungjungsoo.gptmobile.data.agent.tool

import java.time.Instant
import java.time.temporal.ChronoUnit

/** What a search that no engine answered means for the next step. It describes outcomes, never provider text. */
internal object SearchFailureNotice {
    data class Attempt(val engine: String, val outcome: String, val code: String?)

    private val refusals = setOf("challenge", "rate_limited", "cooldown", "access_blocked")

    /** Conditions a provider or the network reported. A reply this app could not read is not one of them. */
    private val external = setOf(
        "CHALLENGE", "RATE_LIMITED", "PROVIDER_COOLDOWN", "SOURCE_ACCESS_BLOCKED", "AUTH_REQUIRED", "AUTHENTICATION_REQUIRED", "AUTHENTICATION_FAILED",
        "TIMEOUT", "NETWORK_TIMEOUT", "CONNECT_TIMEOUT", "TOOL_TIMEOUT", "READ_DEADLINE", "DNS_FAILED", "DNS_RECOVERY", "DNS_RESOLUTION_FAILED",
        "CONNECTION_FAILED", "CONNECTION_REFUSED", "ROUTE_UNAVAILABLE", "CONNECTION_ABORTED", "NETWORK_DISCONNECTED", "STREAM_INTERRUPTED",
        "TRANSPORT_EOF", "TLS_FAILURE", "SERVICE_UNAVAILABLE", "SOURCE_SERVER_ERROR"
    )
    private val httpError = Regex("HTTP_[45][0-9]{2}")

    /** The code of one engine and the HTTP status that it answered with, if there was one. */
    data class Failure(val code: String?, val httpStatus: Int? = null) {
        /** An engine that answered with an error status reported its own condition, whatever the app called it. */
        internal val outside: Boolean get() = code in external || code != null && httpError.matches(code) || code == SearchEvidenceOutcome.UNAVAILABLE.name && httpStatus in 400..599
    }

    /** PROVIDER, UNREADABLE or UNKNOWN for a search in which every engine failed. */
    fun cause(failures: List<Failure>): String = when {
        failures.any { it.code == SearchEvidenceOutcome.PARSE_FAILED.name } -> "UNREADABLE"
        failures.isNotEmpty() && failures.all { it.outside } -> "PROVIDER"
        else -> "UNKNOWN"
    }

    /** The code that kept the cause unknown. The report names it, so that the next one can be explained. */
    fun unexplained(failures: List<Failure>): String? = failures.firstOrNull { !it.outside && it.code != SearchEvidenceOutcome.PARSE_FAILED.name }?.code

    fun text(attempts: List<Attempt>, selectedEngines: Int, retryAtMillis: Long?): String? {
        if (attempts.isEmpty()) return null
        val summary = attempts.distinctBy { it.engine to it.outcome }.take(6).joinToString(", ") { "${it.engine.take(60)}: ${it.outcome.replace('_', ' ')}" }
        val until = retryAtMillis?.let { " before " + Instant.ofEpochMilli(it).truncatedTo(ChronoUnit.SECONDS) }.orEmpty()
        val refused = attempts.all { it.outcome in refusals }
        return buildString {
            append("No selected search engine answered ($summary). ")
            append(if (refused) "Searching again$until returns the same refusal. " else "Do not repeat this exact search now. ")
            append("Read a known page directly if its address is already established, and say which facts could not be checked.")
            if (refused && selectedEngines == 1) {
                append(" This is the only search engine selected, so nothing can take over. The user can add a second one in Settings › Plugins & Tools.")
            }
        }
    }
}
