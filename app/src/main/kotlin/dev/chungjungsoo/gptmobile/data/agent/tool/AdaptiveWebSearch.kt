package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import java.net.URI
import java.util.Locale
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Applied at the dispatch boundary, independently of provider tool-calling support. */
internal data class AdaptiveWebSearch(
    val effort: IntelligenceEffort,
    val dispatches: Int,
    val pages: Int,
    val sources: Int,
    val timeoutMillis: Long
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AdaptiveWebSearch> {
        fun forEffort(effort: IntelligenceEffort?): AdaptiveWebSearch? = when (effort) {
            IntelligenceEffort.INSTANT -> AdaptiveWebSearch(effort, 2, 1, 3, 2_800)
            IntelligenceEffort.FAST -> AdaptiveWebSearch(effort, 3, 2, 5, 6_000)
            IntelligenceEffort.BALANCED -> AdaptiveWebSearch(effort, 6, 2, 8, 10_000)
            IntelligenceEffort.DEEP -> AdaptiveWebSearch(effort, 16, 3, 12, 12_000)
            IntelligenceEffort.PRO -> AdaptiveWebSearch(effort, 32, 5, 20, 12_000)
            null -> null
        }
    }

    val instant: Boolean get() = effort == IntelligenceEffort.INSTANT
    val sequential: Boolean get() = instant || effort == IntelligenceEffort.FAST
}

internal object AuthoritativeSearchEvidence {
    private data class SourceFamily(val terms: Regex, val domains: Set<String>)

    private val families = listOf(
        SourceFamily(Regex("\\b(?:dead|alive|died|passed away|obituary)\\b"), setOf("apnews.com", "reuters.com", "wwe.com")),
        SourceFamily(Regex("\\b(?:weather|forecast|temperature)\\b"), setOf("weather.gc.ca", "weather.gov", "metoffice.gov.uk")),
        SourceFamily(Regex("\\b(?:medical|medicine|vaccine|drug|treatment|health)\\b"), setOf("canada.ca", "fda.gov", "who.int", "pubmed.ncbi.nlm.nih.gov")),
        SourceFamily(Regex("\\b(?:government|statistics|census|population)\\b"), setOf("canada.ca", "statcan.gc.ca", "census.gov", "data.gov")),
        SourceFamily(Regex("\\b(?:release notes|documentation|software|github|api)\\b"), setOf("github.com", "developer.android.com", "learn.microsoft.com", "docs.python.org", "developer.mozilla.org")),
        SourceFamily(Regex("\\b(?:financial|filing|stock|exchange)\\b"), setOf("sec.gov", "sedarplus.ca", "tsx.com", "nasdaq.com")),
        SourceFamily(Regex("\\b(?:research|study|science|paper|doi)\\b"), setOf("pubmed.ncbi.nlm.nih.gov", "crossref.org", "nature.com", "science.org")),
        SourceFamily(Regex("\\b(?:sports|score|nhl|nba|nfl|mlb|fifa)\\b"), setOf("nhl.com", "nba.com", "nfl.com", "mlb.com", "fifa.com"))
    )
    private val excludedWords = setOf("the", "and", "did", "has", "was", "are", "still", "search", "online", "latest", "current", "today", "official", "source", "sources", "dead", "alive", "died", "passed", "away")
    private val words = Regex("[\\p{L}\\p{N}]{3,}")
    private val lifeStatus = families.first().terms
    private val statusEvidence = Regex("\\b(?:dead|died|death|alive|passed away|deceased)\\b")

    private fun text(source: JsonObject, key: String) = (source[key] as? JsonPrimitive)?.content.orEmpty()
    private fun preferred(query: String, source: JsonObject): Boolean {
        val uri = runCatching { URI(text(source, "url")) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.userInfo != null) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return families.any { family ->
            family.terms.containsMatchIn(query) && family.domains.any { host == it || host.endsWith(".$it") }
        }
    }

    fun preferredDomains(query: String): Set<String> {
        val normalized = query.lowercase(Locale.ROOT)
        return families.firstOrNull { it.terms.containsMatchIn(normalized) }?.domains.orEmpty()
    }

    fun sufficient(query: String, sources: List<JsonObject>): Boolean {
        val normalized = query.lowercase(Locale.ROOT)
        val subject = words.findAll(normalized).map { it.value }.filterNot { it in excludedWords }.toSet()
        if (subject.isEmpty()) return false
        return sources.any { source ->
            val snippet = text(source, "snippet")
            val text = (text(source, "title") + " " + snippet).lowercase(Locale.ROOT)
            val tokens = words.findAll(text).map { it.value }.toSet()
            preferred(normalized, source) &&
                snippet.length >= 32 &&
                tokens.containsAll(subject) &&
                (!lifeStatus.containsMatchIn(normalized) || statusEvidence.containsMatchIn(text))
        }
    }

    fun prioritize(query: String, sources: List<JsonObject>): List<JsonObject> {
        val normalized = query.lowercase(Locale.ROOT)
        return sources.sortedByDescending { preferred(normalized, it) }
    }
}
