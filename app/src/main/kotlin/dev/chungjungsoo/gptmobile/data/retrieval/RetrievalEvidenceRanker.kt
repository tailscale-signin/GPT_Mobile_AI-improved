package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal enum class RetrievalSourceAuthority { UNKNOWN, SECONDARY, PRIMARY }

/** Publication age is distinct from retrieval time; an absent date remains unknown. */
internal enum class RetrievalFreshness { UNKNOWN, FUTURE_DATE, WITHIN_30_DAYS, WITHIN_ONE_YEAR, OLDER }

internal data class RetrievalEvidenceCandidate(
    val url: String,
    val title: String = "",
    val snippet: String = "",
    val content: String = "",
    val publishedAtEpochMs: Long? = null,
    val retrievedAtEpochMs: Long? = null,
    val authority: RetrievalSourceAuthority = RetrievalSourceAuthority.UNKNOWN,
    val authorityEvidence: String? = null,
    val contentTruncated: Boolean = false,
    val metadata: JsonObject = JsonObject(emptyMap())
)

internal data class RetrievalRankedList(val queryId: String, val engineId: String, val candidates: List<RetrievalEvidenceCandidate>)

internal data class RetrievalRankContribution(val queryId: String, val engineId: String, val rank: Int)

internal data class RankedRetrievalEvidence(
    val sourceId: String,
    val candidate: RetrievalEvidenceCandidate,
    val canonicalUrl: String,
    val reciprocalRankScore: Double,
    val aliases: List<RetrievalEvidenceCandidate>,
    val contributions: List<RetrievalRankContribution>,
    val freshness: RetrievalFreshness,
    val authority: RetrievalSourceAuthority,
    val contentHash: String?
)

internal enum class RetrievalQuoteMatch { EXACT, WHITESPACE_NORMALIZED, NOT_FOUND, SOURCE_UNAVAILABLE }

/** A matching passage establishes text support, not the truth of the source or claim. */
internal data class RetrievalQuoteValidation(val match: RetrievalQuoteMatch, val sourceTruncated: Boolean) {
    val supported: Boolean get() = match == RetrievalQuoteMatch.EXACT || match == RetrievalQuoteMatch.WHITESPACE_NORMALIZED
}

/** Pure, bounded fusion. No hostname, retrieval timestamp or model assertion establishes authority. */
internal object RetrievalEvidenceRanker {
    private const val RANK_CONSTANT = 60.0
    private const val MAX_LISTS = 64
    private const val MAX_CANDIDATES = 4000
    private const val MIN_DUPLICATE_CONTENT_CHARACTERS = 128
    private const val DAY_MS = 86_400_000L
    private val whitespace = Regex("\\s+")

    private data class Observation(
        val candidate: RetrievalEvidenceCandidate,
        val canonicalUrl: String,
        val contentHash: String?,
        val duplicateHash: String?,
        val contribution: RetrievalRankContribution
    )

    fun rank(lists: List<RetrievalRankedList>, nowEpochMs: Long, limit: Int = 100): List<RankedRetrievalEvidence> {
        require(nowEpochMs >= 0 && limit in 0..200)
        require(lists.size <= MAX_LISTS && lists.sumOf { it.candidates.size.toLong() } <= MAX_CANDIDATES)
        require(lists.all { it.queryId.isNotBlank() && it.engineId.isNotBlank() })
        if (limit == 0) return emptyList()
        val observations = lists.flatMap { list ->
            list.candidates.mapIndexedNotNull { index, candidate ->
                val identity = SearchUrlIdentity.parse(candidate.url) ?: return@mapIndexedNotNull null
                val normalizedContent = normalizeWhitespace(candidate.content)
                val hash = normalizedContent.takeIf(String::isNotEmpty)?.let(::hash)
                Observation(
                    candidate,
                    identity.key,
                    hash,
                    hash.takeIf { !candidate.contentTruncated && normalizedContent.length >= MIN_DUPLICATE_CONTENT_CHARACTERS },
                    RetrievalRankContribution(list.queryId, list.engineId, index + 1)
                )
            }
        }
        val parents = IntArray(observations.size) { it }
        fun owner(index: Int): Int {
            var current = index
            while (parents[current] != current) {
                parents[current] = parents[parents[current]]
                current = parents[current]
            }
            return current
        }
        fun unite(first: Int, second: Int) {
            val left = owner(first)
            val right = owner(second)
            if (left != right) parents[maxOf(left, right)] = minOf(left, right)
        }
        val urls = mutableMapOf<String, Int>()
        val contents = mutableMapOf<String, Int>()
        observations.forEachIndexed { index, observation ->
            urls.putIfAbsent(observation.canonicalUrl, index)?.let { unite(index, it) }
            observation.duplicateHash?.let { digest -> contents.putIfAbsent(digest, index)?.let { unite(index, it) } }
        }
        return observations.indices.groupBy(::owner).values.map { indices ->
            val members = indices.map(observations::get)
            val representative = members.sortedWith(
                compareByDescending<Observation> { it.candidate.content.isNotBlank() && !it.candidate.contentTruncated }
                    .thenByDescending { authority(it.candidate).ordinal }
                    .thenByDescending { it.candidate.content.length }
                    .thenBy { it.contribution.rank }
                    .thenBy { it.canonicalUrl }
                    .thenBy { it.candidate.url }
                    .thenBy { it.candidate.title }
                    .thenBy { it.contentHash.orEmpty() }
                    .thenBy { it.candidate.snippet }
                    .thenBy { it.candidate.publishedAtEpochMs ?: Long.MIN_VALUE }
                    .thenBy { it.candidate.retrievedAtEpochMs ?: Long.MIN_VALUE }
                    .thenBy { it.candidate.authorityEvidence.orEmpty() }
                    .thenBy { it.candidate.authority.ordinal }
                    .thenBy { it.candidate.contentTruncated }
            ).first()
            val sameUrl = members.filter { it.canonicalUrl == representative.canonicalUrl }.map { it.candidate }
            // A page capture may omit search metadata. Fill only a single observed value
            // for this exact URL, never a conflicting date or another syndicated source.
            val candidate = representative.candidate.copy(
                title = representative.candidate.title.ifBlank { sameUrl.map { it.title }.filter(String::isNotBlank).distinct().singleOrNull().orEmpty() },
                publishedAtEpochMs = representative.candidate.publishedAtEpochMs ?: sameUrl.mapNotNull { it.publishedAtEpochMs }.distinct().singleOrNull()
            )
            // Repeated delivery of the same engine/query cannot manufacture another vote.
            val contributions = members.map { it.contribution }.groupBy { it.queryId to it.engineId }.values
                .map { repeated -> repeated.minBy { it.rank } }
                .sortedWith(compareBy<RetrievalRankContribution> { it.queryId }.thenBy { it.engineId })
            val aliases = members.map { it.candidate }.distinct().filter { it != representative.candidate }
                .sortedWith(
                    compareBy<RetrievalEvidenceCandidate> { it.url }.thenBy { it.content }.thenBy { it.title }.thenBy { it.snippet }
                        .thenBy { it.publishedAtEpochMs ?: Long.MIN_VALUE }.thenBy { it.retrievedAtEpochMs ?: Long.MIN_VALUE }
                        .thenBy { it.authority.ordinal }.thenBy { it.authorityEvidence.orEmpty() }.thenBy { it.contentTruncated }
                )
            RankedRetrievalEvidence(
                sourceId = "R" + hash(representative.canonicalUrl + "\n" + representative.contentHash.orEmpty()).take(24),
                candidate = candidate,
                canonicalUrl = representative.canonicalUrl,
                reciprocalRankScore = contributions.sumOf { 1.0 / (RANK_CONSTANT + it.rank) },
                aliases = aliases,
                contributions = contributions,
                freshness = freshness(candidate.publishedAtEpochMs, nowEpochMs),
                authority = authority(candidate),
                contentHash = representative.contentHash
            )
        }.sortedWith(compareByDescending<RankedRetrievalEvidence> { it.reciprocalRankScore }.thenBy { it.canonicalUrl }.thenBy { it.sourceId })
            .take(limit)
    }

    fun validateQuote(quote: String, sourceText: String, sourceTruncated: Boolean = false): RetrievalQuoteValidation {
        val match = when {
            sourceText.isBlank() -> RetrievalQuoteMatch.SOURCE_UNAVAILABLE
            quote.isBlank() -> RetrievalQuoteMatch.NOT_FOUND
            sourceText.contains(quote) -> RetrievalQuoteMatch.EXACT
            normalizeWhitespace(sourceText).contains(normalizeWhitespace(quote)) -> RetrievalQuoteMatch.WHITESPACE_NORMALIZED
            else -> RetrievalQuoteMatch.NOT_FOUND
        }
        return RetrievalQuoteValidation(match, sourceTruncated)
    }

    private fun authority(candidate: RetrievalEvidenceCandidate): RetrievalSourceAuthority =
        candidate.authority.takeIf { !candidate.authorityEvidence.isNullOrBlank() } ?: RetrievalSourceAuthority.UNKNOWN

    private fun freshness(publishedAt: Long?, now: Long): RetrievalFreshness {
        if (publishedAt == null) return RetrievalFreshness.UNKNOWN
        if (publishedAt > now) return RetrievalFreshness.FUTURE_DATE
        val age = runCatching { Math.subtractExact(now, publishedAt) }.getOrNull() ?: return RetrievalFreshness.UNKNOWN
        return when {
            age <= 30 * DAY_MS -> RetrievalFreshness.WITHIN_30_DAYS
            age <= 365 * DAY_MS -> RetrievalFreshness.WITHIN_ONE_YEAR
            else -> RetrievalFreshness.OLDER
        }
    }

    private fun normalizeWhitespace(value: String): String = value.trim().replace(whitespace, " ")

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

/**
 * Selects a bounded projection of captured claims. Similarity is a conservative
 * text heuristic, and does not establish truth or independent reporting.
 */
internal object RetrievalClaimSelection {
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val stop = setOf("the", "a", "an", "of", "in", "on", "to", "and", "is", "was", "were", "what", "which", "for", "by", "at", "did")
    private val qualifiers = setOf("no", "not", "never", "without", "before", "after", "than", "only", "alleged", "reported")

    private fun JsonObject.field(name: String): String = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun tokens(text: String): Set<String> = words.findAll(text.lowercase(Locale.ROOT))
        .map { it.value }.filter { it !in stop }.take(160).toSet()

    private fun qualifiersOf(text: String): List<String> = words.findAll(text.lowercase(Locale.ROOT))
        .map { it.value }.filter { it.any(Char::isDigit) || it in qualifiers }.take(32).toList()

    private fun similar(left: Set<String>, right: Set<String>, leftQualifiers: List<String>, rightQualifiers: List<String>): Boolean {
        if (left.isEmpty() || right.isEmpty() || leftQualifiers != rightQualifiers) return false
        return left.intersect(right).size.toDouble() / left.union(right).size >= 0.80
    }

    fun select(query: String, claims: List<JsonObject>, sources: List<RankedRetrievalEvidence>, limit: Int): List<JsonObject> {
        require(limit in 0..80)
        val byId = sources.associateBy { it.sourceId }
        val queryWords = tokens(query)
        data class Candidate(val claim: JsonObject, val terms: Set<String>, val qualifiers: List<String>, val host: String, val base: Double)
        val remaining = claims.asSequence().take(200).filter { it.field("quoteVerified") == "true" }
            .distinctBy { it.field("claimId") }.mapNotNull { claim ->
                val source = byId[claim.field("sourceId")] ?: return@mapNotNull null
                val terms = tokens(claim.field("text"))
                if (terms.isEmpty() || claim.field("review") == "UNSUPPORTED") return@mapNotNull null
                val relevance = if (queryWords.isEmpty()) 0.0 else terms.intersect(queryWords).size.toDouble() / queryWords.size
                val authority = when (source.authority) {
                    RetrievalSourceAuthority.PRIMARY -> 0.20
                    RetrievalSourceAuthority.SECONDARY -> 0.05
                    else -> 0.0
                }
                val host = runCatching { URI(source.canonicalUrl).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
                Candidate(claim, terms, qualifiersOf(claim.field("text")), host, relevance + authority + if (claim.field("sourceKind") == "CAPTURED_PASSAGE") 0.10 else 0.0)
            }.toMutableList()
        val selected = mutableListOf<Candidate>()
        while (selected.size < limit && remaining.isNotEmpty()) {
            fun score(candidate: Candidate): Double {
                val duplicates = selected.filter { similar(it.terms, candidate.terms, it.qualifiers, candidate.qualifiers) }
                val sameOrigin = duplicates.any { it.host.isNotEmpty() && it.host == candidate.host }
                return candidate.base - when {
                    sameOrigin -> 2.0
                    duplicates.isNotEmpty() -> 0.65
                    else -> 0.0
                }
            }
            val best = remaining.sortedWith(compareByDescending<Candidate> { score(it) }.thenBy { it.claim.field("claimId") }).first()
            // Keep at most one additional corroborating passage for a repeated finding.
            if (selected.count { similar(it.terms, best.terms, it.qualifiers, best.qualifiers) } < 2 &&
                selected.none { similar(it.terms, best.terms, it.qualifiers, best.qualifiers) && it.host.isNotEmpty() && it.host == best.host }
            ) {
                selected += best
            }
            remaining.remove(best)
        }
        return selected.map { it.claim }
    }
}
