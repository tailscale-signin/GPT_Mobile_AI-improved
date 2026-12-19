package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import dev.chungjungsoo.gptmobile.data.research.ResearchSourceDiversity
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchCohortOverlapIndexTest {
    private data class Capture(val version: ResearchWorkVersion, val fields: List<StudyField>, val passages: List<EvidencePassage>, val body: String) {
        fun derive() = ResearchCohortOverlapIndex.derive(version, fields, passages, body)
    }

    private fun capture(work: String, cohort: String? = "Alpha-1", suffix: String = ""): Capture {
        val body = "Registration NCT01234567 enrolled ${cohort?.let { "cohort ID: $it" } ?: "participants"}. The publication reports its own analysis. $suffix"
        val version = ResearchWorkVersion("$work:${researchHash(body)}", work, researchHash(body), sourceUrl = "https://example.org/$work", retrievedAt = 100, coverage = ArticleCoverage.FULL_TEXT_CAPTURED, authority = "public", publicSource = true)
        val passage = EvidencePassage("${version.versionId}:P1", version.versionId, "Methods", 0, body.length, researchHash(body), body)
        fun field(name: String, value: String) = StudyField("${version.versionId}:$name", version.versionId, "overall", name, value, null, Missingness.PRESENT, Json.encodeToString(listOf(passage.passageId)), "validated_model_extraction")
        return Capture(version, listOfNotNull(field("registration", "NCT01234567"), cohort?.let { field("cohort_id", it) }), listOf(passage), body)
    }

    @Test fun distinctPublicationsShareOnlyTheirExplicitCapturedCohortIdentity() {
        val preprint = capture("preprint", suffix = "Early manuscript.")
        val journal = capture("journal", suffix = "Journal publication.")
        val secondary = capture("secondary", suffix = "Separate secondary analysis.")
        val evidence = listOf(preprint, journal, secondary).flatMap { it.derive() }
        val indexed = ResearchCohortOverlapIndex.update(evidence, emptyList(), 200)
        val restored = ResearchCohortOverlapIndex.restore(evidence, indexed.relationships)
        val overlaps = ResearchCohortOverlapIndex.analyze(restored)
        assertEquals(3, overlaps.size)
        assertTrue(overlaps.all { it.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID })
        assertTrue(overlaps.all { it.registryId == "NCT01234567" && it.cohortId == "alpha-1" })
        assertTrue(overlaps.all { pair -> pair.evidence.size == 2 && pair.evidence.all { it.fieldIds.size == 2 && it.passageIds.size == 1 && it.contentHash.isNotBlank() && it.evidenceHash.isNotBlank() } })
        assertEquals(3, restored.map { it.workId }.distinct().size)
        // The relationship is not a DOI alias or a reason to suppress an independent publication.
        val sources = listOf(preprint, journal, secondary).mapIndexed { index, value -> ResearchSource("S$index", value.version.sourceUrl, "Publication $index", status = "Read", passage = value.body, doi = "10.1234/paper$index") }
        assertEquals(3, ResearchSourceDiversity.observe(sources).distinctEvidenceCount)
        assertEquals(preprint.body, preprint.passages.single().quote)
    }

    @Test fun registrationAloneOrDifferentCohortsRemainCandidates() {
        for (pair in listOf(capture("first", null) to capture("second", null), capture("first", "Alpha-1") to capture("second", "Beta-2"))) {
            val result = ResearchCohortOverlapIndex.analyze(pair.first.derive() + pair.second.derive())
            assertEquals(1, result.size)
            assertEquals(ResearchCohortRelationshipStatus.CANDIDATE_SHARED_STUDY, result.single().status)
            assertEquals(null, result.single().cohortId)
        }
    }

    @Test fun changedCaptureQuoteOrUnsupportedFieldCannotCreateAnOverlapReceipt() {
        val value = capture("paper")
        assertTrue(value.copy(version = value.version.copy(contentHash = "changed")).derive().isEmpty())
        assertTrue(value.copy(passages = listOf(value.passages.single().copy(start = 1))).derive().isEmpty())
        assertTrue(value.copy(fields = value.fields.map { it.copy(missingness = Missingness.CONFLICTING) }).derive().isEmpty())
        val renamed = value.copy(fields = value.fields.map { it.copy(name = "population") })
        assertTrue(renamed.derive().isEmpty())
        val invented = value.copy(fields = value.fields.map { if (it.name == "cohort_id") it.copy(value = "Invented") else it })
        assertFalse(invented.derive().any { it.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID })
    }

    @Test fun separatePassagesAndAmbiguousRegistrationsCannotConfirmCohortScope() {
        val value = capture("paper")
        val secondPassage = value.passages.single().copy(passageId = "separate-passsage")
        val separate = value.copy(fields = value.fields.map { if (it.name == "cohort_id") it.copy(passageIdsJson = Json.encodeToString(listOf(secondPassage.passageId))) else it }, passages = value.passages + secondPassage)
        assertFalse(separate.derive().any { it.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID })
        val ambiguous = capture("paper", suffix = "An additional registration is NCT12345678.")
        assertFalse(ambiguous.derive().any { it.status == ResearchCohortRelationshipStatus.CONFIRMED_SAME_COHORT_ID })
    }

    @Test fun historicalCaptureReceiptsSurviveButNeverAttachToAnotherCaptureOrFieldRevision() {
        val first = capture("paper", suffix = "First capture.")
        val second = capture("paper", suffix = "Updated capture.")
        val original = ResearchCohortOverlapIndex.update(first.derive(), emptyList(), 100)
        val updated = ResearchCohortOverlapIndex.update(second.derive(), original.relationships, 200)
        assertEquals(first.derive().toSet(), ResearchCohortOverlapIndex.restore(first.derive(), updated.relationships).toSet())
        assertEquals(second.derive().toSet(), ResearchCohortOverlapIndex.restore(second.derive(), updated.relationships).toSet())
        assertTrue(ResearchCohortOverlapIndex.analyze(first.derive() + second.derive()).isEmpty())
        assertTrue(ResearchCohortOverlapIndex.restore(second.derive(), original.relationships).isEmpty())
        val changed = first.copy(fields = first.fields.map { it.copy(provenance = "changed extraction") })
        assertTrue(ResearchCohortOverlapIndex.restore(changed.derive(), original.relationships).isEmpty())
        val malformed = original.relationships.map { it.copy(provenance = "{\"schemaVersion\":99,\"evidence\":[]}") }
        assertTrue(ResearchCohortOverlapIndex.restore(first.derive(), malformed).isEmpty())
    }
}
