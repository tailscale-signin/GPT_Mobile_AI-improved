package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import java.math.BigDecimal

/** Reuse saved-profile identity rules while exposing each UID once to keyed dropdowns. */
internal fun crawlerSavedProfileChoices(profiles: List<RetrievalProfileItem>): List<RetrievalProfileChoice> =
    retrievalProfileChoices(profiles, allowNone = false).filter { it.selection?.mode == RetrievalProfileMode.SAVED_PROFILE }

internal fun crawlerStrategyLabel(strategy: CrawlerProcessingStrategy): String = when (strategy) {
    CrawlerProcessingStrategy.FAST -> "Fast"
    CrawlerProcessingStrategy.ADAPTIVE -> "Adaptive"
    CrawlerProcessingStrategy.DEEP -> "Deep"
}

internal fun crawlerStrategyDescription(strategy: CrawlerProcessingStrategy): String = when (strategy) {
    CrawlerProcessingStrategy.FAST -> "Prioritize useful passages and stop early with minimal AI processing."
    CrawlerProcessingStrategy.ADAPTIVE -> "Use AI only where it improves extraction, relevance or evidence coverage."
    CrawlerProcessingStrategy.DEEP -> "Examine more relevant pages and compare their supporting evidence."
}

internal fun crawlerUsd(micros: Long): String {
    val amount = BigDecimal.valueOf(micros.coerceAtLeast(0), 6).stripTrailingZeros()
    return "$" + amount.setScale(maxOf(2, amount.scale())).toPlainString()
}

internal fun crawlerUsageLabel(micros: Long, known: Boolean): String = if (known) crawlerUsd(micros) else "Pending"

/** Exact micro-USD input; an invalid value never changes a saved budget. */
internal fun crawlerBudgetMicros(input: String): Long? {
    if (!input.matches(Regex("(?:0(?:\\.[0-9]{0,6})?|\\.[0-9]{1,6})"))) return null
    val amount = input.toBigDecimalOrNull() ?: return null
    if (amount < BigDecimal.ZERO || amount > BigDecimal("0.50")) return null
    return runCatching { amount.movePointRight(6).longValueExact() }.getOrNull()
}

internal fun crawlerCanResume(state: String, running: Boolean): Boolean = !running && state in setOf("PAUSED", "RUNNING")
internal fun crawlerCanPause(state: String, running: Boolean): Boolean = running && state == "RUNNING"

internal const val CRAWLER_COMPARISON_PREVIEW_LIMIT = 8

internal data class CrawlerComparisonSourcePreview(val sourceId: String, val url: String, val contentHash: String, val passage: String, val shortened: Boolean = false)
internal data class CrawlerComparisonPreview(val relation: String, val verification: String, val left: CrawlerComparisonSourcePreview, val right: CrawlerComparisonSourcePreview, val rationale: String, val shortened: Boolean = false)

/** Keep restored evidence bounded without upgrading a model assessment into truth verification. */
internal fun crawlerComparisonPreviews(comparisons: Sequence<CrawlerComparisonPreview>): List<CrawlerComparisonPreview> {
    fun CrawlerComparisonSourcePreview.bounded() = copy(
        sourceId = sourceId.take(256),
        url = url.take(4096),
        contentHash = contentHash.take(64),
        passage = passage.take(4000),
        shortened = shortened || sourceId.length > 256 || url.length > 4096 || contentHash.length > 64 || passage.length > 4000
    )
    return comparisons.take(CRAWLER_COMPARISON_PREVIEW_LIMIT).map { comparison ->
        comparison.copy(
            relation = comparison.relation.take(64),
            verification = comparison.verification.take(64),
            left = comparison.left.bounded(),
            right = comparison.right.bounded(),
            rationale = comparison.rationale.take(1000),
            shortened = comparison.shortened || comparison.relation.length > 64 || comparison.verification.length > 64 || comparison.rationale.length > 1000
        )
    }.toList()
}

internal fun crawlerComparisonLabel(relation: String): String = when (relation) {
    "supports" -> "Model reports support"
    "contradicts" -> "Model reports disagreement"
    "unresolved" -> "Model left the relationship unresolved"
    else -> "Model comparison"
}

internal fun crawlerComparisonStatus(verification: String): String = when (verification) {
    "MODEL_COMPARISON" -> "MODEL_COMPARISON · Source passages retained; claim truth unverified."
    "MODEL_COMPARISON_REMOTE_EVIDENCE" -> "MODEL_COMPARISON_REMOTE_EVIDENCE · The second source was unavailable locally when this comparison was saved. Claim truth unverified."
    else -> "Unrecognized model comparison status · Claim truth unverified."
}
