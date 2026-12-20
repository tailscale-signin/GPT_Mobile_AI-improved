package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.CombinedModelResponse
import dev.chungjungsoo.gptmobile.presentation.ui.chat.combinedSynthesisPrompt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedCollectionTest {
    private val finding = "The council approved 12 houses in 1930."
    private fun source(id: String, text: String) = CombinedModelResponse(id, id, content = text, claimExtractionVersion = 5)

    @Test fun strictReplaySuppressesOnlyRedundantProseWithoutLosingNewDetails() {
        val sources = listOf(source("a", finding))
        fun render(version: Int, chunk: Int): CombinedPassageDecoder {
            val decoder = CombinedPassageDecoder(sources.map { it.copy(claimExtractionVersion = version) }, CombinedEvidenceLedger(), 10000, strictRecords = true)
            val records = listOf(finding, finding, finding.replace("12", "14"), "The council did not approve the proposed houses in 1930.")
            val wire = records.mapIndexed { i, text ->
                """{"type":"passage","seq":${i + 1},"id":"P$i","text":"$text","claims":[],"contributors":[],"evidence":[]}"""
            }.joinToString("\n", postfix = "\n")
            val deltas = wire.chunked(chunk).flatMap { decoder.accept(it) } + decoder.accept("", true)
            assertEquals(decoder.answer(), deltas.joinToString(""))
            assertTrue(decoder.passages.all { it.matches(decoder.answer()) })
            return decoder
        }
        assertEquals(4, render(4, 1).passages.size)
        val result = render(5, 1)
        assertEquals(3, result.passages.size)
        assertEquals(1, result.duplicatesRemoved)
        assertEquals(result.answer(), render(5, 1024).answer())
    }

    @Test fun headingsPreventIdenticalResultsFromDifferentRoutesBeingCollapsed() {
        val body = "Patients reported improved walking distance after treatment."
        val sources = listOf(source("a", "## Inhalation\n\n$body"), source("b", "## Hydrogen-rich water\n\n$body"))
        val claims = CombinedClaimSemantics.records(sources)
        assertEquals(setOf("INHALATION", "ORAL_WATER"), claims.flatMap { it.qualifiers.routes }.toSet())
        assertEquals(2, claims.size)
        val mapping = CombinedAnswerMappings.get("After inhalation, $body", sources)
        assertFalse(mapping.claims.single { "b" in it.profileUids }.fullyLinked)
    }

    @Test fun retainedEvidenceCannotCrossSectionsThroughTheComparisonCache() {
        val finding = "Patients reported improved walking distance after treatment."
        val claims = CombinedClaimSemantics.records(listOf(source("a", "## Inhalation\n\n$finding"), source("b", "## Hydrogen-rich water\n\n$finding")))
        val record = CombinedEvidenceRecord("gas", "https://example.org/gas", passage = "Patients reported improved walking distance after treatment with inhalation.", retrieval = "READABLE_PASSAGE")
        val window = CombinedEvidenceVerifier.Window()
        val edges = claims.associate { it.id to CombinedEvidenceVerifier.assessClaim(it, CombinedEvidenceLedger(listOf(record)), window).edges }
        assertTrue(edges.getValue("C1.1").any { it.relation == "TEXT_SUPPORT" })
        assertTrue(edges.getValue("C2.1").isEmpty())
    }

    @Test fun citationNumbersAreNotOpposingResults() {
        val sources = listOf(source("a", "$finding PMID 12345678"), source("b", "$finding PMID 98765432"))
        assertTrue(CombinedConflictDetector.scan(sources).candidates.isEmpty())
    }

    @Test fun distinguishDifferentScopesFromOpposingOutcomes() {
        val yes = "Hydrogen inhalation significantly improved walking distance in adult patients."
        val no = "Hydrogen inhalation did not improve walking distance in adult patients."
        fun conflicts(text: String) = CombinedConflictDetector.scan(listOf(source("a", yes), source("b", text))).candidates
        assertTrue(conflicts(no).isNotEmpty())
        assertTrue(conflicts(no.replace("adult", "pediatric")).isEmpty())
        assertTrue(conflicts(no.replace("inhalation", "rich water")).isEmpty())
    }

    @Test fun conflictPayloadPairsEachFindingWithItsOwnRegisteredSource() {
        val other = finding.replace("12", "14")
        fun record(id: String, text: String) = CombinedEvidenceRecord(id, "https://example.org/$id", passage = text, retrieval = "READABLE_PASSAGE")
        val evidence = CombinedEvidenceLedger(listOf(record("first", finding), record("second", other)))
        val prompt = combinedSynthesisPrompt("Explain the housing decision", listOf(source("a", finding), source("b", other)), evidence = evidence)
        val body = Json.parseToJsonElement(prompt).jsonObject
        val conflict = body.getValue("potential_conflicts").jsonArray.single().jsonObject
        assertEquals("first", conflict.getValue("left_source_ids").jsonArray.single().jsonPrimitive.content)
        assertEquals("second", conflict.getValue("right_source_ids").jsonArray.single().jsonPrimitive.content)
        assertTrue(body.getValue("source_disagreements").jsonArray.isNotEmpty())
        assertFalse(prompt.contains("Adjudicate disputes"))
    }
}
