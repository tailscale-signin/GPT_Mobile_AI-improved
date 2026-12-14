package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

@Serializable
enum class ResearchPublicationStatus { RETRACTED, CORRECTION_REPORTED, EXPRESSION_OF_CONCERN, PREPRINT, PEER_REVIEWED, NOT_PEER_REVIEWED, EXPLICITLY_NOT_RETRACTED }

/** A dated provider observation, distinct from publication date and article acquisition time. */
@Serializable
data class ResearchPublicationStatusObservation(
    val schemaVersion: Int = 1,
    val subjectId: String,
    val status: ResearchPublicationStatus,
    val provider: String,
    val providerRecordId: String,
    val recordUrl: String,
    val recordDigest: String,
    val assertion: String,
    val relatedPublicationId: String? = null,
    val eventDate: String? = null,
    val observedAtMillis: Long = 0,
    val providerReceiptId: String = ""
) {
    fun valid(): Boolean = schemaVersion == 1 &&
        subjectId.length in 1..512 &&
        provider in setOf("crossref", "pubmed", "europepmc", "openalex", "arxiv", "datacite") &&
        providerRecordId.length in 1..512 &&
        recordUrl.startsWith("https://") &&
        recordUrl.length <= 2048 &&
        recordDigest.matches(Regex("[a-f0-9]{64}")) &&
        assertion.length in 1..512 &&
        observedAtMillis > 0 &&
        providerReceiptId.length in 1..128 &&
        (relatedPublicationId == null || relatedPublicationId.length in 1..512) &&
        (eventDate == null || eventDate.length <= 32)
}

fun researchPublicationObservations(value: JsonElement?): List<ResearchPublicationStatusObservation> = (value as? JsonArray).orEmpty().take(64).mapNotNull {
    runCatching { Json.decodeFromJsonElement(ResearchPublicationStatusObservation.serializer(), it) }.getOrNull()?.takeIf { observation -> observation.valid() }
}

fun ResearchSource.applicablePublicationObservations(): List<ResearchPublicationStatusObservation> {
    val aliases = SourceIdentity.create(url, title, doi = doi, pmid = pmid, pmcid = pmcid, publicationYear = publicationYear).workAliases + paperId
    return publicationStatusObservations.filter { it.valid() && it.subjectId in aliases }
}

fun withResearchPublicationStatus(source: ResearchSource, observations: List<ResearchPublicationStatusObservation>): ResearchSource {
    val retained = (source.publicationStatusObservations + observations).distinct().takeLast(64)
    val value = source.copy(publicationStatusObservations = retained)
    val statuses = value.applicablePublicationObservations().map { it.status }.toSet()
    return value.copy(
        isRetracted = if (ResearchPublicationStatus.RETRACTED in statuses) true else source.isRetracted,
        isPreprint = if (ResearchPublicationStatus.PREPRINT in statuses) true else source.isPreprint,
        reviewStatus = when {
            ResearchPublicationStatus.PREPRINT in statuses -> "preprint"
            ResearchPublicationStatus.NOT_PEER_REVIEWED in statuses -> "not_peer_reviewed"
            ResearchPublicationStatus.PEER_REVIEWED in statuses -> "confirmed_peer_reviewed"
            else -> source.reviewStatus
        }
    )
}
