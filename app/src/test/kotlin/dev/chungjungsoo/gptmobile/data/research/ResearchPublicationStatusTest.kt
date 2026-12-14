package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.research.academic.AcademicPaper
import dev.chungjungsoo.gptmobile.data.research.academic.applyAcademicPublicationUpdates
import dev.chungjungsoo.gptmobile.data.research.academic.crossrefPublicationUpdates
import dev.chungjungsoo.gptmobile.data.research.academic.observeAcademicPublicationStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchPublicationStatusTest {
    private fun paper() = AcademicPaper("doi:10.1234/original", "A study", "https://doi.org/10.1234/original", doi = "10.1234/original", publicationType = "randomized controlled trial")
    private fun source(paper: AcademicPaper) = withResearchPublicationStatus(
        ResearchSource("S1", paper.canonicalUrl, paper.title, "Read", "The reported study methods and results are retained as an exact original capture.", doi = paper.doi, paperId = paper.paperId, versionId = "captured-v1", retrievedAt = 900, publicationType = paper.publicationType, reviewStatus = paper.reviewStatus),
        paper.publicationStatusObservations
    )
    private val peerQuestion = ResearchQuestion("Q1", "What was observed?", requirement = ResearchEvidenceRequirement(peerReviewed = true))

    @Test fun fetchTimeAndPublicationTypeNeverInventPeerReview() {
        val plain = observeAcademicPublicationStatus(paper(), "crossref", "metadata-receipt", 100)
        assertTrue(plain.publicationStatusObservations.isEmpty())
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(peerQuestion, source(plain)))
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(peerQuestion, source(plain).copy(reviewStatus = "peer_reviewed")))
        val reviewed = observeAcademicPublicationStatus(paper().copy(reviewStatus = "peer_reviewed"), "crossref", "explicit-review-receipt", 101)
        assertEquals(ResearchRequirementResult.SATISFIED, assessResearchRequirement(peerQuestion, source(reviewed)))
        val preprint = observeAcademicPublicationStatus(paper().copy(isPreprint = true, reviewStatus = "preprint"), "arxiv", "preprint-receipt", 102)
        assertEquals(ResearchRequirementResult.UNSUITABLE, assessResearchRequirement(peerQuestion, source(preprint)))
    }

    @Test fun pubmedCorrectionAndRetractionDirectionsRemainExplicitAndDated() {
        val corrected = observeAcademicPublicationStatus(paper().copy(relatedVersions = listOf("ErratumIn:pmid:2")), "pubmed", "correction-receipt", 123)
        val correctedSource = source(corrected)
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(ResearchQuestion("Q1", "What was reported?"), correctedSource))
        assertEquals(123L, correctedSource.publicationStatusObservations.single().observedAtMillis)
        assertEquals(900L, correctedSource.retrievedAt)
        assertEquals("pmid:2", correctedSource.publicationStatusObservations.single().relatedPublicationId)
        val retracted = observeAcademicPublicationStatus(paper().copy(relatedVersions = listOf("RetractionIn:pmid:3")), "pubmed", "retraction-receipt", 124)
        assertTrue(retracted.isRetracted == true)
        assertEquals(ResearchRequirementResult.UNSUITABLE, assessResearchRequirement(ResearchQuestion("Q1", "What was reported?"), source(retracted)))
        val notice = observeAcademicPublicationStatus(paper().copy(relatedVersions = listOf("RetractionOf:pmid:3", "ErratumFor:pmid:2")), "pubmed", "notice-receipt", 125)
        assertTrue(notice.publicationStatusObservations.isEmpty())
    }

    @Test fun crossrefNoticeUpdatesItsSubjectAndNeverRetractsItself() {
        val row = Json.parseToJsonElement("""{"DOI":"10.1234/notice","update-to":[{"DOI":"10.1234/original","type":"retraction","updated":{"date-parts":[[2025,3,4]]}}]}""").jsonObject
        val draft = crossrefPublicationUpdates(row)
        assertEquals("doi:10.1234/original", draft.single().subjectId)
        assertEquals("2025-3-4", draft.single().eventDate)
        assertFalse(draft.single().valid())
        val notice = observeAcademicPublicationStatus(AcademicPaper("doi:10.1234/notice", "A notice", "https://doi.org/10.1234/notice", doi = "10.1234/notice", publicationStatusObservations = draft), "crossref", "notice-request", 100)
        assertFalse(notice.isRetracted == true)
        val applied = applyAcademicPublicationUpdates(listOf(paper(), notice))
        assertTrue(applied.first().isRetracted == true)
        assertFalse(applied.last().isRetracted == true)
        assertEquals(researchHash(row.toString()), applied.first().publicationStatusObservations.single().recordDigest)
        val reverse = Json.parseToJsonElement("""{"DOI":"10.1234/original","updated-by":[{"DOI":"10.1234/notice","type":"correction"}]}""").jsonObject
        assertEquals("doi:10.1234/original", crossrefPublicationUpdates(reverse).single().subjectId)
    }

    @Test fun cacheReadsRetainTheOriginalObservationAndReceipt() {
        val first = observeAcademicPublicationStatus(paper().copy(isRetracted = true), "openalex", "original-request", 100)
        val cached = observeAcademicPublicationStatus(first, "openalex", "cached-result-delivery", 999)
        assertEquals(first, cached)
        assertEquals("original-request", cached.publicationStatusObservations.single().providerReceiptId)
        assertEquals(100L, cached.publicationStatusObservations.single().observedAtMillis)
        val legacy = paper().copy(observedAtMillis = 70, reviewStatus = "peer_reviewed")
        assertTrue(observeAcademicPublicationStatus(legacy, "crossref", "new-cache-read", 999).publicationStatusObservations.isEmpty())
    }

    @Test fun wrongSubjectMissingReceiptAndMalformedObservationCannotPromoteStatus() {
        val reviewed = source(observeAcademicPublicationStatus(paper().copy(reviewStatus = "peer_reviewed"), "crossref", "record-request", 100))
        val observation = reviewed.publicationStatusObservations.single()
        for (invalid in listOf(observation.copy(subjectId = "doi:10.1234/other"), observation.copy(providerReceiptId = ""), observation.copy(observedAtMillis = 0), observation.copy(recordDigest = "changed"))) {
            val value = reviewed.copy(publicationStatusObservations = listOf(invalid))
            assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(peerQuestion, value))
        }
        val snapshot = ResearchSnapshot("Research evidence", sources = listOf(reviewed))
        val restored = requireNotNull(ResearchSnapshot.parse(snapshot.json())).sources.single()
        assertEquals(reviewed.publicationStatusObservations, restored.publicationStatusObservations)
        assertEquals("captured-v1", restored.versionId)
        assertEquals(900L, restored.retrievedAt)
        val corrected = reviewed.copy(publicationStatusObservations = listOf(observation.copy(status = ResearchPublicationStatus.CORRECTION_REPORTED, observedAtMillis = 101)))
        val merged = mergeResearchSnapshots(listOf(snapshot), snapshot.copy(sources = listOf(corrected))).sources.single()
        assertEquals(2, merged.publicationStatusObservations.size)
        assertEquals(ResearchRequirementResult.METADATA_REQUIRED, assessResearchRequirement(peerQuestion, merged))
    }
}
