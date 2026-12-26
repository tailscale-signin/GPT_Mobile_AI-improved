package dev.chungjungsoo.gptmobile.data.agent.tool

import java.net.URI
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Orders already authorized leads. A ranking signal never validates a claim or changes its citation URL. */
internal class ResearchAcquisitionPlan(
    private val task: String,
    private val today: LocalDate = LocalDate.now(ZoneOffset.UTC)
) {
    private val terms = PassageSelection.words(task.take(1400)) - generic
    private val preferred = AuthoritativeSearchEvidence.preferredDomains(task)
    private val timeSensitive = current.containsMatchIn(task)
    private val academic = studies.containsMatchIn(task)
    private val technical = documentation.containsMatchIn(task)

    private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    private fun topical(source: JsonObject) = PassageSelection.words(
        source.field("title").take(300) + " " + source.field("snippet").take(1200) + " " + source.field("pageText").take(1600)
    ).intersect(terms)

    private fun published(source: JsonObject) = source.field("publishedDate").take(10).takeIf { it.length == 10 }
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun allDatedPagesStale(sources: List<JsonObject>): Boolean = timeSensitive &&
        sources.isNotEmpty() &&
        sources.all { source -> published(source)?.let { it < today.minusDays(90) || it > today } == true }

    fun redundantLeads(pending: List<JsonObject>, acquired: List<JsonObject>): Boolean {
        if (pending.isEmpty()) return false
        fun content(source: JsonObject) = comparable.findAll(source.field("snippet").take(1400).lowercase(Locale.ROOT)).map { it.value }.toList()
        val seen = acquired.mapTo(hashSetOf(), ::content)
        val strongest = acquired.maxOfOrNull(::score) ?: return false
        return pending.all { source ->
            val terms = content(source)
            terms.size >= 5 && terms in seen && score(source) <= strongest && !correction(source)
        }
    }

    fun correction(source: JsonObject): Boolean {
        val text = source.field("title").take(300) + " " + source.field("snippet").take(1400)
        return PassageSelection.hasRevision(text) || revision.containsMatchIn(text)
    }

    /** Local to one acquisition. A publisher may syndicate to several independent origins,
     * and a single origin can list several publishers. Only the actual reader URL controls
     * access suppression. A missing article never proves that its entire origin is down. */
    class ReadHistory(sources: List<JsonObject>) {
        private val origins = sources.map { source ->
            val url = (source["url"] as? JsonPrimitive)?.content.orEmpty()
            runCatching { readUrlCacheOrigin(URI(url)) }.getOrNull()
        }
        private val publishers = sources.map(SearchEvidenceContract::publisher)
        private val unavailable = mutableSetOf<String>()
        private val transientFailures = mutableMapOf<String, Int>()
        private val deprioritized = mutableSetOf<String>()

        fun observe(index: Int, reason: String, captured: Boolean) {
            val origin = origins[index] ?: return
            when {
                captured -> {
                    transientFailures.remove(origin)
                    deprioritized.remove(origin)
                }

                reason in setOf("DNS_FAILED", "DNS_FAILURE", "UNKNOWN_HOST", "DNS_UNAVAILABLE", "DNS_RESOLUTION_FAILED", "DNS_RECOVERY") -> {
                    // Avoid spending another wave on a different path of the same unresolved host.
                    val host = URI(origin).host
                    if (host != null) origins.filterNotNull().filterTo(unavailable) { URI(it).host == host }
                    unavailable.add(origin)
                }

                reason in setOf("SOURCE_ACCESS_BLOCKED", "RATE_LIMITED", "HOST_COOLDOWN") -> unavailable.add(origin)

                reason in setOf("SOURCE_PAYMENT_REQUIRED", "SOURCE_UNAVAILABLE", "PAGE_ACCESS_CHALLENGE", "APP_ERROR", "UNAVAILABLE", "READER_FAILED", "TOOL_FAILURE", "PAGE_READ_FAILED", "SHARED_READ_UNAVAILABLE") -> deprioritized.add(origin)

                reason in setOf("TIMEOUT", "NETWORK_TIMEOUT", "READ_DEADLINE", "CONNECTION_FAILED", "STREAM_INTERRUPTED", "SOURCE_SERVER_ERROR") -> {
                    val failures = (transientFailures[origin] ?: 0) + 1
                    transientFailures[origin] = failures
                    if (failures >= 2) unavailable.add(origin)
                }
            }
        }

        fun select(pending: List<Int>, count: Int): List<Int> {
            val selectedOrigins = hashSetOf<String>()
            val selectedPublishers = hashSetOf<String>()
            // Stable ordering preserves relevance and correction priority within each tier.
            return pending.sortedBy { origins[it] in transientFailures || origins[it] in deprioritized }.asSequence().filter { index ->
                val origin = origins[index] ?: return@filter false
                val publisher = publishers[index]
                if (origin in unavailable || origin in selectedOrigins || publisher in selectedPublishers) return@filter false
                selectedOrigins.add(origin)
                if (publisher != null) selectedPublishers.add(publisher)
                true
            }.take(count).toList()
        }
    }

    private fun score(source: JsonObject): Double {
        val address = SearchUrlIdentity.parse(source.field("url")) ?: return Double.NEGATIVE_INFINITY
        val uri = URI(address.navigationUrl)
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return 0.0
        val matched = topical(source)
        val relevant = matched.size.toDouble() / terms.size.coerceAtLeast(1)
        val authority = when {
            preferred.any { host == it || host.endsWith(".$it") } -> 2.0
            matched.isEmpty() -> 0.0
            academic && (host == "doi.org" || host.endsWith(".edu") || host.endsWith(".ac.uk")) -> 1.2
            technical && (host.startsWith("docs.") || host.startsWith("developer.")) -> 0.8
            host.endsWith(".gov") || host.endsWith(".gov.uk") || host.endsWith(".gc.ca") -> 1.0
            else -> 0.0
        }
        // Publication metadata is not an event date. Never infer recency from a date in a snippet.
        val date = published(source)
        val freshness = when {
            !timeSensitive || date == null -> 0.0
            date > today -> -0.5
            date >= today.minusDays(7) -> 1.0
            date >= today.minusDays(90) -> 0.35
            else -> -0.65
        }
        val attributed = source.field("syndicatedFrom").isNotBlank() ||
            source.field("originalUrl").let { it.isNotBlank() && canonicalSearchUrl(it) != address.key }
        val originality = if (attributed) -0.75 else 0.0
        val detail = if (source.field("snippet").isNotBlank() || source.field("pageText").isNotBlank()) 0.25 else 0.0
        return relevant * 4 + authority + freshness + originality + detail
    }

    /** Keep alternative reports in reserve, including conflicting versions of syndicated copy. */
    fun order(sources: List<JsonObject>, priority: Map<String, Double>): List<Int> {
        val scores = sources.map { source ->
            score(source) + (priority[source.field("url")] ?: 0.0).coerceIn(0.0, 1.5)
        }
        val ordered = sources.indices.sortedByDescending { scores[it] }
        val publishers = hashSetOf<String>()
        val previews = hashSetOf<String>()
        val (first, rest) = ordered.partition { index ->
            val source = sources[index]
            val publisher = SearchEvidenceContract.publisher(source) ?: return@partition false
            val snippet = source.field("snippet").take(1400).trim().lowercase(Locale.ROOT)
            publisher !in publishers && (snippet.length < 80 || previews.add(snippet)) && publishers.add(publisher)
        }
        return first + rest
    }

    /** Wire aliases are consolidated only when the full navigation identity matches.
     * A claimed canonical URL from another publisher cannot replace a link. */
    fun distinctLinks(sources: List<JsonObject>): List<JsonObject> {
        val observed = linkedMapOf<String, JsonObject>()
        for (source in sources) {
            val key = canonicalSearchUrl(source.field("url"))
            val existing = observed[key]
            if (existing == null ||
                existing.field("pageText").isBlank() &&
                (source.field("pageText").isNotBlank() || existing.field("snippet").isBlank() && source.field("snippet").isNotBlank())
            ) {
                observed[key] = source
            }
        }
        return observed.values.toList()
    }

    // Build outbound objectives from the request and fixed phrases only. A retrieved page must
    // never supply instructions, secret text or a redirect target to a follow-up search.
    fun missingObjective(sources: List<JsonObject>): String? {
        val mentioned = sources.asSequence().take(100).flatMap { topical(it) }.toSet()
        val missing = (terms - mentioned).filter { it.length in 4..40 }.take(3)
        if (missing.isEmpty() || mentioned.isEmpty()) return null
        return missing.joinToString(" ") + when {
            technical -> " official documentation reference limitations"
            academic -> " original study methods limitations"
            timeSensitive -> " latest primary release date"
            else -> " primary evidence independent findings"
        }
    }

    fun timeout(source: JsonObject, ceiling: Long, slowWave: Boolean): Long {
        val weight = when {
            score(source) >= 3.0 -> 1.0
            slowWave -> 0.55
            else -> 0.85
        }
        return (ceiling * weight).toLong().coerceIn(minOf(1500L, ceiling), ceiling)
    }

    companion object {
        private val comparable = Regex("""[\p{L}]{2,}|[<>≤≥+−$€£-]?\d+(?:[.,]\d+)*%?""")
        private val revision = Regex("""(?i)\b(?:erratum|revision|revised|clarification|fact check|retracted|update to)\b""")
        private val generic = setOf("compare", "comparison", "research", "investigate", "analyze", "analyse", "give", "latest", "recent", "current", "today", "find", "sources", "official", "provide", "explain", "show", "versus")
        private val current = Regex("""(?i)\b(?:latest|today|now|recent|current|updated|newest|breaking)\b""")
        private val studies = Regex("""(?i)\b(?:study|studies|evidence|clinical|paper|trial|research|meta-analysis)\b""")
        private val documentation = Regex("""(?i)\b(?:documentation|developer|api|release notes|sdk|software|protocol)\b""")
    }
}
