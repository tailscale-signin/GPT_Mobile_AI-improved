package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.diagnostics.SearchEffortReceipt

/** Per participant, after admission. A specialized writer owns its own review and
 * a changed slider must never grant tools, persist private work or mix participants. */
internal class IntelligenceTurnRoute(
    val effort: IntelligenceEffort?,
    translation: Boolean,
    combined: Boolean,
    repository: Boolean,
    gateway: Boolean,
    research: Boolean,
    val spoken: Boolean
) {
    val owner = when {
        translation -> IntelligenceExecutionOwner.TRANSLATION
        combined -> IntelligenceExecutionOwner.COMBINED
        repository -> IntelligenceExecutionOwner.GITHUB
        gateway -> IntelligenceExecutionOwner.GATEWAY
        research -> IntelligenceExecutionOwner.RESEARCH
        else -> IntelligenceExecutionOwner.ORDINARY
    }

    fun participantKey(turnKey: String, profileUid: String) = "$turnKey:$profileUid"

    fun transientWork(privateTurn: Boolean, temporary: Boolean?) = privateTurn || temporary != false

    fun advisoryLimit(ledgerAvailable: Boolean, checkpointAvailable: Boolean, searchFailed: Boolean, sourcesPending: Boolean): Int =
        if (!ledgerAvailable || !checkpointAvailable || (searchFailed && effort?.isProOrUltra != true) || sourcesPending || owner != IntelligenceExecutionOwner.ORDINARY) {
            0
        } else {
            effort?.budget?.advisoryCalls ?: 0
        }

    /** Counts describe acquired evidence. They never imply independent verification. */
    fun acquisition(receipt: SearchEffortReceipt?, failed: Boolean): String? {
        if (receipt == null || receipt.effort != effort) return null
        val evidence = receipt.evidence
        if (failed || evidence?.sourceCount == 0) {
            val cooldown = receipt.sourceHealth.any { it.outcome == "cooldown" || it.outcome == "challenge" }
            return if (cooldown) "Search cooling down · live check unavailable" else "No usable sources · live check unavailable"
        }
        if (evidence == null) return null
        val pages = evidence.pagesRead
        return buildList {
            add(if (evidence.sourceCount == 1) "1 source" else "${evidence.sourceCount} sources")
            add(
                when (pages) {
                    0 -> "previews only"
                    1 -> "1 page with text"
                    else -> "$pages pages with text"
                }
            )
            if (evidence.publisherCount > 0) {
                add(if (evidence.publisherCount == 1) "1 publisher" else "${evidence.publisherCount} publishers")
            }
            if (receipt.cacheHits > 0) add("reused results")
            when {
                "SOURCE_CONFLICT_UNRESOLVED" in evidence.unresolvedReasons -> add("conflicting reports")
                evidence.unresolvedReasons.isNotEmpty() -> add("evidence incomplete")
            }
        }.joinToString(" · ")
    }
}
