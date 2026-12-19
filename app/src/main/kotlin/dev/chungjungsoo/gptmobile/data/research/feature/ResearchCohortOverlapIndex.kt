package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal enum class ResearchCohortRelationshipStatus { CANDIDATE_SHARED_STUDY, CONFIRMED_SAME_COHORT_ID }

/** A relationship between publications, never an alias that merges the publications. */
@Serializable
internal data class ResearchCohortEvidence(
    val schemaVersion: Int = 1,
    val workId: String,
    val versionId: String,
    val contentHash: String,
    val registryId: String,
    val cohortId: String? = null,
    val status: ResearchCohortRelationshipStatus,
    val fieldIds: List<String>,
    val passageIds: List<String>,
    val evidenceHash: String
) {
    val familyId: String get() = researchHash("research-study-relationship-v1|$registryId|${cohortId.orEmpty()}|$status")
}

@Serializable
internal data class ResearchCohortMembership(val schemaVersion: Int = 1, val evidence: List<ResearchCohortEvidence>)

@Serializable
internal data class ResearchCohortOverlap(
    val leftWorkId: String,
    val rightWorkId: String,
    val status: ResearchCohortRelationshipStatus,
    val registryId: String,
    val cohortId: String?,
    val evidence: List<ResearchCohortEvidence>
)

internal data class ResearchCohortIndexUpdate(val families: List<ResearchStudyFamily>, val relationships: List<WorkStudyRelationship>)

/**
 * Registration alone establishes a candidate study relationship. A shared, explicitly
 * labelled cohort ID establishes the same reported cohort identity; it does not estimate
 * participant overlap, establish statistical independence or suppress either paper.
 */
internal object ResearchCohortOverlapIndex {
    private val registryPattern = Regex("(?i)(?<![A-Z0-9])(?:NCT[0-9]{8}|ISRCTN[0-9]{8}|ACTRN[0-9]{14}|DRKS[0-9]{8}|UMIN[0-9]{9}|CHICTR[A-Z0-9-]{5,24})(?![A-Z0-9])")

    fun derive(version: ResearchWorkVersion, fields: List<StudyField>, passages: List<EvidencePassage>, source: String): List<ResearchCohortEvidence> {
        if (version.workId.isBlank() || version.versionId.isBlank() || version.contentHash != researchHash(source)) return emptyList()
        val byId = passages.filter {
            it.versionId == version.versionId &&
                it.start >= 0 &&
                it.end > it.start &&
                it.end <= source.length &&
                it.end - it.start == it.quote.length &&
                source.substring(it.start, it.end) == it.quote &&
                researchHash(it.quote) == it.textHash
        }.associateBy { it.passageId }
        fun cited(field: StudyField): List<EvidencePassage> {
            if (field.versionId != version.versionId || field.missingness != Missingness.PRESENT || field.value.isNullOrBlank()) return emptyList()
            val ids = runCatching { Json.decodeFromString<List<String>>(field.passageIdsJson) }.getOrNull() ?: return emptyList()
            if (ids.isEmpty() || ids.size > 12 || ids.distinct().size != ids.size || ids.any { it !in byId }) return emptyList()
            val values = ids.map(byId::getValue)
            return values.takeIf { it.any { passage -> field.value in passage.quote } }.orEmpty()
        }
        val registrations = fields.filter { it.name == "registration" }.flatMap { field ->
            val quotes = cited(field)
            if (quotes.isEmpty()) emptyList() else registryPattern.findAll(field.value.orEmpty()).map { match -> Triple(match.value.uppercase(), field, quotes) }.toList()
        }
        fun receipt(registry: String, cohort: String?, boundFields: List<StudyField>, quotes: List<EvidencePassage>): ResearchCohortEvidence {
            val distinctFields = boundFields.distinctBy { it.fieldId }.sortedBy { it.fieldId }
            val distinctQuotes = quotes.distinctBy { it.passageId }.sortedBy { it.passageId }
            return ResearchCohortEvidence(
                workId = version.workId, versionId = version.versionId, contentHash = version.contentHash,
                registryId = registry, cohortId = cohort,
                status = if (cohort == null) ResearchCohortRelationshipStatus.CANDIDATE_SHARED_STUDY else ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID,
                fieldIds = distinctFields.map { it.fieldId }, passageIds = distinctQuotes.map { it.passageId },
                evidenceHash = researchHash(Json.encodeToString(distinctFields) + "\n" + Json.encodeToString(distinctQuotes))
            )
        }
        val candidates = registrations.map { (registry, field, quotes) -> receipt(registry, null, listOf(field), quotes) }
        val confirmed = fields.filter { it.name == "cohort_id" }.mapNotNull { field ->
            val cohort = field.value?.trim()?.takeIf { it.length in 2..120 } ?: return@mapNotNull null
            val quotes = cited(field)
            val label = Regex("(?i)(?:\\bcohort(?:\\s+(?:id|identifier|name))?\\s*[:=#-]?\\s*[\"']?${Regex.escape(cohort)}(?![\\p{L}\\p{N}])|(?<![\\p{L}\\p{N}])${Regex.escape(cohort)}\\s+cohort\\b)")
            val labelled = quotes.filter { label.containsMatchIn(it.quote) }
            if (labelled.isEmpty()) return@mapNotNull null
            // A registry in another paragraph or outcome does not prove this cohort's scope.
            val scoped = registrations.filter { (_, registration, registrationQuotes) ->
                (registration.outcomeKey == field.outcomeKey || registration.outcomeKey == "overall") &&
                    registrationQuotes.any { registered -> labelled.any { it.passageId == registered.passageId } }
            }
            val registry = scoped.map { it.first }.distinct().singleOrNull() ?: return@mapNotNull null
            val labelledRegistries = labelled.flatMap { registryPattern.findAll(it.quote).map { match -> match.value.uppercase() }.toList() }.distinct()
            if (labelledRegistries != listOf(registry)) return@mapNotNull null
            receipt(registry, cohort.lowercase().replace(Regex("\\s+"), " "), scoped.map { it.second } + field, scoped.flatMap { it.third } + labelled)
        }
        return (candidates + confirmed).distinctBy { it.familyId to it.evidenceHash }.take(64)
    }

    fun update(evidence: List<ResearchCohortEvidence>, existing: List<WorkStudyRelationship>, now: Long): ResearchCohortIndexUpdate {
        val families = evidence.distinctBy { it.familyId }.map {
            ResearchStudyFamily(it.familyId, it.registryId, Json.encodeToString(it.copy(workId = "", versionId = "", contentHash = "", fieldIds = emptyList(), passageIds = emptyList(), evidenceHash = "")), now)
        }
        val relationships = evidence.groupBy { it.workId to it.familyId }.map { (key, receipts) ->
            val prior = existing.firstOrNull { it.workId == key.first && it.studyId == key.second }?.let { row ->
                runCatching { Json.decodeFromString<ResearchCohortMembership>(row.provenance) }.getOrNull()?.takeIf { it.schemaVersion == 1 }?.evidence
            }.orEmpty().filter { it.schemaVersion == 1 && it.workId == key.first && it.familyId == key.second }
            val retained = (prior + receipts).distinctBy { Triple(it.versionId, it.contentHash, it.evidenceHash) }.takeLast(32)
            WorkStudyRelationship(key.first, key.second, Json.encodeToString(ResearchCohortMembership(evidence = retained)), now)
        }
        return ResearchCohortIndexUpdate(families, relationships)
    }

    /** Stored receipts count only while their exact version, fields and quoted passages revalidate. */
    fun restore(current: List<ResearchCohortEvidence>, relationships: List<WorkStudyRelationship>): List<ResearchCohortEvidence> = relationships.flatMap { row ->
        if (row.provenance.length > 128 * 1024) return@flatMap emptyList()
        val membership = runCatching { Json.decodeFromString<ResearchCohortMembership>(row.provenance) }.getOrNull()
        if (membership?.schemaVersion != 1) return@flatMap emptyList()
        membership.evidence.filter { it.schemaVersion == 1 && it.workId == row.workId && it.familyId == row.studyId && it in current }
    }.distinct()

    fun analyze(evidence: List<ResearchCohortEvidence>): List<ResearchCohortOverlap> {
        val result = mutableListOf<ResearchCohortOverlap>()
        evidence.groupBy { it.familyId }.values.forEach { family ->
            val works = family.groupBy { it.workId }.toSortedMap().values.toList()
            for (left in works.indices) {
                for (right in left + 1 until works.size) {
                    val sample = works[left].first()
                    result += ResearchCohortOverlap(works[left].first().workId, works[right].first().workId, sample.status, sample.registryId, sample.cohortId, (works[left] + works[right]).distinct())
                }
            }
        }
        val confirmed = result.filter { it.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID }
        return result.filter { overlap -> overlap.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID || confirmed.none { it.leftWorkId == overlap.leftWorkId && it.rightWorkId == overlap.rightWorkId && it.registryId == overlap.registryId } }
            .sortedWith(compareBy({ it.leftWorkId }, { it.rightWorkId }, { it.registryId }, { it.cohortId.orEmpty() }))
    }
}
