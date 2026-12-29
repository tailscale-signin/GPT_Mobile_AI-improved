package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.model.ResearchContentScope

/**
 * A new turn can ask its own readers to re-open public leads. It can never
 * inherit a previous verdict, private endpoint, passage, claim or source count.
 * Reader permissions, redirects and the current domain policy still apply.
 */
internal fun ResearchSnapshot.continuationLeads(
    question: String,
    scope: ResearchContentScope,
    target: Int,
    allowedUrl: (String) -> Boolean
): List<ResearchSource> {
    if (task.trim() != question.trim() || question.isBlank() || target <= 0) return emptyList()
    return sources.asSequence()
        .filter { it.publicCapture && (it.readable || it.status in setOf("Discovered", "Metadata only", "Deferred")) && it.isRetracted != true && it.retrievalReceipt.isNotBlank() }
        .filter { source ->
            when (scope) {
                ResearchContentScope.WEB_ONLY -> source.paperId.isBlank()
                ResearchContentScope.PAPERS_ONLY -> source.paperId.isNotBlank()
                ResearchContentScope.WEB_AND_PAPERS -> true
            }
        }
        .filter { allowedUrl(it.url) }
        .sortedBy { it.readable }
        .distinctBy { it.equivalenceGroup.ifBlank { it.canonicalUrl } }
        .take(target.coerceAtMost(100))
        .map { source ->
            ResearchSource(
                "lead",
                source.url,
                source.title,
                engines = listOf("report-recheck"),
                paperId = source.paperId,
                doi = source.doi,
                pmid = source.pmid,
                pmcid = source.pmcid,
                publicationYear = source.publicationYear
            )
        }.toList()
}
