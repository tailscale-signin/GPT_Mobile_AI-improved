package dev.chungjungsoo.gptmobile.data.research

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchStructuredOutputTest {
    private val passage = "The source reports a measured outcome and states the observed limitations."
    private val source = ResearchSource("S1", "https://example.org/study", "Study", "Read", passage, versionId = "v1")
    private fun row(quote: String = passage) = buildJsonObject {
        put("text", "A measured outcome and limitations were reported.")
        put("sourceId", "S1")
        put("questionId", "Q1")
        put("quote", quote)
        put("facts", JsonArray(emptyList()))
    }

    @Test fun truncatedEnvelopeSalvagesOnlyCompleteGroundedRecords() {
        val raw = "{\"packetComplete\":true,\"claims\":[${row()}, {\"text\":\"unfinished"
        val recovered = requireNotNull(ResearchStructuredOutput.salvageExtraction(raw, source, allowedQuestionIds = setOf("Q1")))
        assertEquals(1, recovered.claims.size)
        assertEquals("v1", recovered.claims.single().sourceVersion)
        assertEquals(researchHash(passage), recovered.claims.single().passageHash)
        assertFalse(recovered.envelopeComplete)
        assertFalse(recovered.packetComplete)
        assertEquals(researchHash(raw), recovered.rawDigest)
        assertNull(ResearchStructuredOutput.salvageExtraction(raw, source, allowedQuestionIds = setOf("Q2")))
        assertNull(ResearchStructuredOutput.salvageExtraction(raw, source, packetEnd = 30))
    }

    @Test fun completeSmallObjectAndGenuineEmptyResultStayValid() {
        val full = "{\"claims\":[${row()}]}"
        assertTrue(requireNotNull(ResearchStructuredOutput.salvageExtraction(full, source)).packetComplete)
        val empty = requireNotNull(ResearchStructuredOutput.salvageExtraction("{\"packetComplete\":true,\"claims\":[]}", source))
        assertTrue(empty.envelopeComplete)
        assertTrue(empty.packetComplete)
        assertTrue(empty.claims.isEmpty())
        assertNull(ResearchStructuredOutput.salvageExtraction("{\"claims\":[", source))
        assertNull(ResearchStructuredOutput.salvageExtraction("{\"claims\":[${row("An invented quotation that never appeared in the source.")}]}", source))
    }

    @Test fun lexicalRecoveryDoesNotReadClaimKeysFromUntrustedStringsOrInventNumericalFacts() {
        assertNull(ResearchStructuredOutput.salvageExtraction("{\"untrusted\":\"claims\",\"claims\":[${row()}", source))
        val numerical = source.copy(passage = "The sample comprised 42 participants with measured outcomes.")
        assertNull(ResearchStructuredOutput.salvageExtraction("{\"claims\":[${row(numerical.passage)}", numerical))
        val mixed = "{\"claims\":[${row()},${row("An invented quotation that never appeared in the source.")}] }"
        val recovered = requireNotNull(ResearchStructuredOutput.salvageExtraction(mixed, source))
        assertEquals(1, recovered.claims.size)
        assertEquals(1, recovered.rejectedRows)
        assertFalse(recovered.packetComplete)
    }
}
