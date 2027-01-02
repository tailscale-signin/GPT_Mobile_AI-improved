package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.research.SearchPerformanceBook
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class SearchServiceObservation(
    val engine: String,
    val route: String,
    val outcome: String,
    val httpStatus: Int? = null,
    val requestSent: Boolean?,
    val bodyReceived: Boolean,
    val observedAt: Long,
    val retryAt: Long = 0,
    val message: String
)

/** Contains no credential or query. A cached failure retains the original observation. */
object SearchServiceHealth {
    private val mutable = MutableStateFlow<Map<String, SearchServiceObservation>>(emptyMap())
    val observations = mutable.asStateFlow()
    fun record(id: String, observation: SearchServiceObservation) {
        val safeRoute = runCatching {
            val uri = java.net.URI(observation.route)
            if (uri.host == null) "Unspecified endpoint" else java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toASCIIString()
        }.getOrDefault("Unavailable")
        mutable.update { previous ->
            val bounded = previous.entries.filterNot { it.key == id }.sortedByDescending { it.value.observedAt }.take(127).associate { it.toPair() }
            bounded + (id to observation.copy(route = safeRoute))
        }
    }
}

data class EffectiveSearchEngine(val id: String, val name: String, val authorized: Boolean, val reason: String)

/** Shared scheduling rules for authorized engines. Observations never grant authority. */
internal object SearchRoutingPolicy {
    private val recentQuery = Regex("""(?i)\b(?:today|latest|news|recent|yesterday|breaking|updated|this week)\b""")
    private val words = Regex("""[\p{L}\p{N}]{2,}""")
    private val queryStopWords = setOf("what", "when", "where", "which", "how", "why", "who", "the", "and", "for", "does", "is", "are", "was", "were", "about", "latest", "current", "today", "please", "search", "find", "sources", "source", "information", "compare", "comparison", "versus", "with", "from", "that", "this", "have", "has", "can", "you", "your", "in", "on", "to", "of", "an", "at", "by", "it")

    fun timeSensitive(query: String): Boolean = recentQuery.containsMatchIn(query.take(1400))

    fun localNetworkFailure(outcome: String, code: String?): Boolean = outcome == "dns_failed" ||
        code in setOf("DNS_FAILED", "DNS_RECOVERY", "DNS_RESOLUTION_FAILED", "NETWORK_DISCONNECTED", "CONNECTION_ABORTED")

    fun serviceCooldown(outcome: String): Boolean = outcome in setOf("authentication_failed", "rate_limited", "challenge")

    fun observeForeground(outcome: String, code: String?, sameNetwork: Boolean): Boolean =
        !localNetworkFailure(outcome, code) && (sameNetwork || serviceCooldown(outcome))

    /** A relevant preview is useful retrieval evidence, not proof that its claims were verified. */
    fun evidenceQuality(query: String, sources: List<JsonObject>, authoritative: Boolean = false): Int {
        if (sources.isEmpty()) return 0
        if (authoritative) return 100
        val topic = words.findAll(query.take(2_000).lowercase(Locale.ROOT)).map { it.value }.filterNot { it in queryStopWords }.toSet()
        if (topic.isEmpty()) return 25
        val required = minOf(3, topic.size)
        val useful = sources.take(100).any { source ->
            val snippet = (source["snippet"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(4_096)
            if (snippet.trim().length < 32) return@any false
            val title = (source["title"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(512)
            val available = words.findAll("$title $snippet".lowercase(Locale.ROOT)).map { it.value }.toSet()
            topic.count { it in available } >= required
        }
        return if (useful) 65 else 25
    }

    data class Performance(
        val latencyMillis: Long,
        val observedAt: Long,
        val pausedUntil: Long,
        val reliability: Int,
        val quality: Int,
        val failures: Int
    )

    fun recent(history: Performance?, now: Long): Performance? =
        history?.takeIf { now - it.observedAt in 0..300_000L }

    fun blocked(
        preflight: String?,
        hasPreflight: Boolean,
        observed: SearchServiceObservation?,
        history: Performance?,
        now: Long
    ): String? {
        if (preflight != null) return preflight
        if (!hasPreflight && observed != null && observed.retryAt > now) {
            return if (observed.outcome == "AUTH_REQUIRED" || observed.httpStatus == 401) "authentication_failed" else "cooldown"
        }
        val recent = recent(history, now) ?: return null
        if (observed?.outcome == "SUCCESS" && observed.observedAt > recent.observedAt) return null
        return "cooldown".takeIf { recent.pausedUntil > now }
    }

    fun rank(
        blocked: String?,
        history: Performance?,
        observed: SearchServiceObservation?,
        historicalReliability: Int,
        sequential: Boolean,
        now: Long,
        learned: SearchPerformanceBook.Estimate? = null
    ): Long {
        if (blocked != null) return Long.MAX_VALUE
        val recent = recent(history, now)
        val measured = learned?.takeUnless { it.pooled }
        val success = observed?.let { it.outcome == "SUCCESS" && now - it.observedAt in 0..300_000L } == true
        val reliability = recent?.reliability ?: measured?.usefulRate ?: if (success) 80 else historicalReliability.coerceIn(0, 100)
        val latency = recent?.latencyMillis ?: measured?.predictedMillis ?: if (success) 1_000L else 1_500L
        // Empty responses should not outrank an untried engine solely on latency.
        val quality = recent?.quality ?: measured?.quality ?: 0
        val usefulLatency = if ((recent != null || measured != null) && quality < 65) maxOf(latency, 1_500L) else latency
        val prior = if (recent == null && learned?.pooled == true) ((70 - learned.usefulRate) * 10L - (learned.quality - 50) * 3L).coerceIn(-300L, 1_000L) else 0L
        return usefulLatency + (100 - reliability) * 30L + (recent?.failures ?: 0) * 600L -
            quality * (if (sequential) 6L else 20L) + prior
    }
}
