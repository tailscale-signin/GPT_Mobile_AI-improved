package dev.chungjungsoo.gptmobile.data.agent.tool

import java.time.Instant
import java.time.temporal.ChronoUnit

/** What a search that no engine answered means for the next step. It describes outcomes, never provider text. */
internal object SearchFailureNotice {
    data class Attempt(val engine: String, val outcome: String, val code: String?)

    private val refusals = setOf("challenge", "rate_limited", "cooldown", "access_blocked")

    /** Conditions a provider or the network reported. A reply this app could not read is not one of them. */
    private val external = setOf(
        "CHALLENGE", "RATE_LIMITED", "PROVIDER_COOLDOWN", "SOURCE_ACCESS_BLOCKED", "AUTH_REQUIRED",
        "TIMEOUT", "NETWORK_TIMEOUT", "READ_DEADLINE", "DNS_FAILED", "DNS_RECOVERY", "DNS_RESOLUTION_FAILED",
        "CONNECTION_FAILED", "CONNECTION_ABORTED", "NETWORK_DISCONNECTED", "STREAM_INTERRUPTED", "TRANSPORT_EOF", "SERVICE_UNAVAILABLE"
    )

    /** PROVIDER, UNREADABLE or UNKNOWN for a search in which every engine failed. */
    fun cause(codes: List<String?>): String = when {
        codes.any { it == SearchEvidenceOutcome.PARSE_FAILED.name } -> "UNREADABLE"
        codes.isNotEmpty() && codes.all { it in external } -> "PROVIDER"
        else -> "UNKNOWN"
    }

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
