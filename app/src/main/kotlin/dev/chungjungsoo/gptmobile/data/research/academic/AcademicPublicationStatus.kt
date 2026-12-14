package dev.chungjungsoo.gptmobile.data.research.academic

import dev.chungjungsoo.gptmobile.data.research.ResearchPublicationStatus
import dev.chungjungsoo.gptmobile.data.research.ResearchPublicationStatusObservation
import dev.chungjungsoo.gptmobile.data.research.SourceIdentity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Called once for fresh metadata; cached records retain their original observation and receipt. */
internal fun observeAcademicPublicationStatus(paper: AcademicPaper, provider: String, receiptId: String, observedAtMillis: Long): AcademicPaper {
    if (paper.observedAtMillis != null) return paper
    require(observedAtMillis > 0 && receiptId.isNotBlank())
    val digest = researchHash(Json.encodeToString(paper.copy(publicationStatusObservations = emptyList(), providerReceipts = emptyList(), observedAtMillis = null)))
    val recordId = paper.providerRecordId.ifBlank { paper.paperId }
    fun observed(status: ResearchPublicationStatus, assertion: String, related: String? = null) = ResearchPublicationStatusObservation(
        subjectId = paper.paperId, status = status, provider = provider, providerRecordId = recordId,
        recordUrl = paper.canonicalUrl, recordDigest = digest, assertion = assertion,
        relatedPublicationId = related, observedAtMillis = observedAtMillis, providerReceiptId = receiptId
    )
    val explicit = buildList {
        if (paper.isRetracted == true) add(observed(ResearchPublicationStatus.RETRACTED, "provider_explicit_retraction_flag_or_publication_type"))
        if (paper.isRetracted == false) add(observed(ResearchPublicationStatus.EXPLICITLY_NOT_RETRACTED, "provider_explicit_not_retracted_flag"))
        if (paper.isPreprint == true || paper.reviewStatus == "preprint") add(observed(ResearchPublicationStatus.PREPRINT, "provider_explicit_preprint_type"))
        if (paper.reviewStatus in setOf("peer_reviewed", "confirmed_peer_reviewed")) add(observed(ResearchPublicationStatus.PEER_REVIEWED, "provider_explicit_peer_review_status"))
        if (paper.reviewStatus == "not_peer_reviewed") add(observed(ResearchPublicationStatus.NOT_PEER_REVIEWED, "provider_explicit_not_peer_reviewed_status"))
        if (provider == "pubmed") {
            paper.relatedVersions.forEach { relation ->
                val kind = when (relation.substringBefore(':')) {
                    "RetractionIn", "RetractedandRepublishedIn" -> ResearchPublicationStatus.RETRACTED
                    "ErratumIn", "CorrectedandRepublishedIn" -> ResearchPublicationStatus.CORRECTION_REPORTED
                    "ExpressionOfConcernIn" -> ResearchPublicationStatus.EXPRESSION_OF_CONCERN
                    else -> null
                }
                if (kind != null) add(observed(kind, "CommentsCorrections:${relation.substringBefore(':')}", relation.substringAfter(':')))
            }
        }
    }
    val bound = paper.publicationStatusObservations.map { it.copy(observedAtMillis = observedAtMillis, providerReceiptId = receiptId) }
    return applyAcademicPublicationUpdates(listOf(paper.copy(observedAtMillis = observedAtMillis, providerReceipts = (paper.providerReceipts + receiptId).distinct(), publicationStatusObservations = (bound + explicit).distinct().take(64)))).single()
}

/** Crossref update-to points from a notice to the UPDATED work, not the reverse. */
internal fun crossrefPublicationUpdates(row: JsonObject): List<ResearchPublicationStatusObservation> {
    fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    val noticeDoi = SourceIdentity.normalizeDoi(row.string("DOI"))
    if (noticeDoi.isBlank()) return emptyList()
    return listOf("update-to", "updated-by").flatMap { field ->
        (row[field] as? JsonArray).orEmpty().take(32).mapNotNull { value ->
            val update = value as? JsonObject ?: return@mapNotNull null
            val relatedDoi = SourceIdentity.normalizeDoi(update.string("DOI"))
            val subject = if (field == "updated-by") noticeDoi else relatedDoi
            val status = when (update.string("type").lowercase()) {
                "retraction", "withdrawal" -> ResearchPublicationStatus.RETRACTED
                "correction", "erratum", "corrigendum", "new_version" -> ResearchPublicationStatus.CORRECTION_REPORTED
                "expression_of_concern", "expression-of-concern" -> ResearchPublicationStatus.EXPRESSION_OF_CONCERN
                else -> return@mapNotNull null
            }
            if (subject.isBlank() || relatedDoi.isBlank()) return@mapNotNull null
            val date = (((update["updated"] as? JsonObject)?.get("date-parts") as? JsonArray)?.firstOrNull() as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.take(3)?.joinToString("-")
            ResearchPublicationStatusObservation(
                subjectId = "doi:$subject", status = status, provider = "crossref", providerRecordId = "doi:$noticeDoi",
                recordUrl = "https://doi.org/$noticeDoi", recordDigest = researchHash(row.toString()), assertion = "$field:${update.string("type")}",
                relatedPublicationId = "doi:${if (field == "updated-by") relatedDoi else noticeDoi}", eventDate = date
            )
        }
    }
}

/** Apply a correctly directed notice to the matching already returned paper only. */
internal fun applyAcademicPublicationUpdates(papers: List<AcademicPaper>): List<AcademicPaper> {
    val observations = papers.flatMap { it.publicationStatusObservations }.filter { it.valid() }
    return papers.map { paper ->
        val aliases = SourceIdentity.create(paper.canonicalUrl, paper.title, doi = paper.doi, pmid = paper.identifiers["pmid"].orEmpty(), pmcid = paper.identifiers["pmcid"].orEmpty()).workAliases + paper.paperId
        val relevant = observations.filter { it.subjectId in aliases }
        paper.copy(
            isRetracted = if (relevant.any { it.status == ResearchPublicationStatus.RETRACTED }) true else paper.isRetracted,
            publicationStatusObservations = (paper.publicationStatusObservations + relevant).distinct().take(64)
        )
    }
}
