package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchUrlIdentity
import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject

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
