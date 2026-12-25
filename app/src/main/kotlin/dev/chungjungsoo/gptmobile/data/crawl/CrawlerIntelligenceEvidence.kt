package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
data class CrawlerIntelligenceProgress(
    val strategy: CrawlerProcessingStrategy = CrawlerProcessingStrategy.ADAPTIVE,
    val profileUid: String? = null,
    val profileName: String = "",
    val acquisitionActive: Int = 0,
    val inferenceActive: Int = 0,
    val relevantPages: Int = 0,
    val cacheHits: Int = 0,
    val verifiedFindings: Int = 0,
    val pendingReview: Int = 0,
    val spentCloudMicros: Long = 0,
    val reservedCloudMicros: Long = 0,
    val diagnostics: List<String> = emptyList(),
    val notice: String = "",
    val acquisitionLimit: Int = 8,
    val inferenceLimit: Int = 2,
    val cloudBudgetMicros: Long = 500_000,
    val cloudUsageKnown: Boolean = true,
    val cloudReceipts: List<CrawlerCloudReceipt> = emptyList()
)

/** One atomic root-total receipt; revisions are comparable only within the same Gateway ledger. */
@Serializable
data class CrawlerCloudReceipt(
    val ledgerScope: String,
    val rootRunId: String,
    val accountingRevision: Long,
    val spentCloudMicros: Long,
    val reservedCloudMicros: Long,
    val cloudUsageKnown: Boolean
)

@Serializable
data class CrawlerFinding(
    val claim: String,
    val passage: String,
    val startOffset: Int,
    val endOffset: Int,
    val sourceId: String,
    val sourceUrl: String,
    val contentHash: String,
    val retrievedAt: Long,
    val kind: String = "SOURCE_OBSERVATION",
    val verification: String = "PASSAGE_MATCH",
    val model: String? = null,
    val profileUid: String? = null,
    val publishedAt: String? = null,
    val offsetUnit: String = "UTF16_CODE_UNIT_V1"
)

@Serializable
data class CrawlerSourceComparison(
    val relation: String,
    val leftSourceId: String,
    val rightSourceId: String,
    val leftContentHash: String,
    val rightContentHash: String,
    val leftPassage: String,
    val rightPassage: String,
    val leftUrl: String,
    val rightUrl: String,
    val rationale: String,
    val verification: String = "MODEL_COMPARISON",
    val claimTruthVerified: Boolean = false
)

@Serializable
data class CrawlerPageAnalysis(
    val schemaVersion: Int = 1,
    val queryHash: String,
    val contentHash: String,
    val profileIdentity: String,
    val findings: List<CrawlerFinding>,
    val relevant: Boolean,
    val method: String,
    val cacheHit: Boolean = false,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val spentCloudMicros: Long = 0,
    val reservedCloudMicros: Long = 0,
    val notice: String = "",
    val cloudUsageKnown: Boolean = true,
    val comparisons: List<CrawlerSourceComparison> = emptyList(),
    val cloudReceipt: CrawlerCloudReceipt? = null
) {
    val accountingRevision: Long get() = cloudReceipt?.accountingRevision ?: 0
}

/** Passage matching proves support is retained, not that the source's assertion is true. */
internal object CrawlerEvidenceVerifier {
    private val terms = Regex("[\\p{L}\\p{N}]{3,}")
    private val stopWords = setOf("the", "and", "for", "with", "what", "which", "that", "this", "from", "are", "how", "does", "about", "please")
    fun queryTerms(query: String): Set<String> = terms.findAll(query.lowercase()).map { it.value }.filterNot { it in stopWords }.take(64).toSet()

    fun deterministic(page: CrawlPage, query: String, verification: Boolean): CrawlerPageAnalysis {
        val wanted = queryTerms(query)
        val candidates = Regex("[^\\n.!?]+(?:[.!?]+|$)").findAll(page.content).filter { it.value.trim().length >= 24 }
            .map { match -> match.range.first to match.value }.take(2000).toList()
        val ranked = candidates.sortedByDescending { (_, text) -> wanted.count { text.contains(it, ignoreCase = true) } }
        val excerpts = ranked.take(6).map { (offset, text) ->
            val passage = text.take(1000)
            CrawlerFinding(passage.trim(), passage, offset, offset + passage.length, page.sourceId, page.finalUrl, crawlHash(page.content), page.retrievedAt, verification = if (verification) "PASSAGE_MATCH" else "UNVERIFIED")
        }
        val findings = if (excerpts.isEmpty() && page.content.isNotBlank()) {
            val text = page.content.take(1000)
            listOf(CrawlerFinding(text, text, 0, text.length, page.sourceId, page.finalUrl, crawlHash(page.content), page.retrievedAt, verification = if (verification) "PASSAGE_MATCH" else "UNVERIFIED"))
        } else {
            excerpts
        }
        return CrawlerPageAnalysis(queryHash = crawlHash(query), contentHash = crawlHash(page.content), profileIdentity = "deterministic-v1", findings = findings, relevant = wanted.isEmpty() || wanted.any { page.content.contains(it, ignoreCase = true) }, method = "DETERMINISTIC_PASSAGES")
    }

    fun validate(page: CrawlPage, finding: CrawlerFinding): Boolean = finding.sourceId == page.sourceId &&
        finding.sourceUrl == page.finalUrl &&
        finding.contentHash == crawlHash(page.content) &&
        finding.offsetUnit == "UTF16_CODE_UNIT_V1" &&
        finding.startOffset >= 0 &&
        finding.endOffset > finding.startOffset &&
        finding.endOffset <= page.content.length &&
        page.content.substring(finding.startOffset, finding.endOffset) == finding.passage &&
        finding.claim.length in 1..4000 &&
        finding.passage.length in 1..4000

    fun coverage(query: String, findings: List<CrawlerFinding>): Set<String> = queryTerms(query).filterTo(linkedSetOf()) { term -> findings.any { it.passage.contains(term, ignoreCase = true) } }

    fun enoughEvidence(query: String, findings: List<CrawlerFinding>, strategy: CrawlerProcessingStrategy): Boolean {
        val wanted = queryTerms(query)
        if (wanted.isEmpty() || findings.any { it.verification != "PASSAGE_MATCH" }) return false
        val sources = findings.mapNotNull { runCatching { URI(it.sourceUrl).host }.getOrNull() }.toSet()
        val minimum = when (strategy) {
            CrawlerProcessingStrategy.FAST -> 2
            CrawlerProcessingStrategy.ADAPTIVE -> 3
            CrawlerProcessingStrategy.DEEP -> 5
        }
        return sources.size >= minimum && coverage(query, findings).containsAll(wanted)
    }

    /** Numeric differences are review candidates, never a factual contradiction verdict. */
    fun conflicts(findings: List<CrawlerFinding>): List<String> {
        val numbers = Regex("\\b[0-9]+(?:[.,][0-9]+)?\\b")
        return findings.filter { numbers.containsMatchIn(it.claim) }.groupBy { numbers.replace(it.claim.lowercase(), "#").trim() }
            .filterValues { group -> group.map { it.sourceUrl }.distinct().size > 1 && group.map { it.claim }.distinct().size > 1 }
            .keys.take(8).map { "Potential numeric disagreement; review source passages: ${it.take(160)}" }
    }
}
