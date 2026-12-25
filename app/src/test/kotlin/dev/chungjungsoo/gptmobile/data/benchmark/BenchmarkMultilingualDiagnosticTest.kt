package dev.chungjungsoo.gptmobile.data.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkMultilingualDiagnosticTest {
    @Test fun canonicalPortugueseRepresentationDoesNotChangeOriginalGrade() {
        val question = BenchmarkIntelligenceQuestion("pt", "multilingual-4", "Multilingual", "Portuguese", "NÃO")
        for (version in BenchmarkAnswerContract.LEGACY_VERSION..BenchmarkAnswerContract.VERSION) {
            val observation = benchmarkQuestionAnswerObservation(question, "NA\u0303O", false, version, true)
            assertEquals(true, observation.semanticValueMatch)
            assertEquals(false, observation.originalValueGrade)
            assertEquals("MULTILINGUAL_ENUM_REPRESENTATION_MISMATCH", observation.reason)
            assertEquals("intelligence-answer-observation-v5-multilingual", observation.policy)
            for (invalid in listOf("NAO", "NO", "NÃO/SIM", "NÃO.", "Answer: NÃO", "NÃＯ", "NÃO\u200b")) {
                val rejected = benchmarkQuestionAnswerObservation(question, invalid, false, version, true)
                assertEquals(false, rejected.semanticValueMatch)
                assertEquals(false, rejected.originalValueGrade)
            }
            assertEquals("INCORRECT_VALUE", benchmarkQuestionAnswerObservation(question, "SIM", false, version, true).reason)
        }
        val legacy = benchmarkQuestionAnswerObservation(question, "NA\u0303O", false, 4, true)
        assertEquals(false, legacy.semanticValueMatch)
    }

    @Test fun ownedGermanChoicesRejectAmbiguityAndUnqualifiedContracts() {
        val question = BenchmarkIntelligenceQuestion("de", "multilingual-3", "Multilingual", "German", "NEIN")
        val wrong = benchmarkQuestionAnswerObservation(question, "JA", false, 6, true)
        assertEquals(false, wrong.semanticValueMatch)
        assertEquals("INCORRECT_VALUE", wrong.reason)
        val right = benchmarkQuestionAnswerObservation(question, "nein", true, 6, true)
        assertEquals(true, right.semanticValueMatch)
        assertEquals(true, right.originalValueGrade)
        assertFalse(benchmarkMultilingualEnumDiagnostic(listOf("JA", "NEIN"), "NEIN", "JA NEIN").first == true)
        assertNull(benchmarkMultilingualEnumDiagnostic(listOf("JA", "NEIN"), "NO", "NO").first)
        assertTrue(benchmarkMultilingualEnumDiagnostic(listOf("JA", "NEIN"), "NEIN", "nein").first == true)
    }

    @Test fun rejectsNoncanonicalCaseAliasesWithoutChangingGrades() {
        val portuguese = BenchmarkIntelligenceQuestion("pt", "multilingual-4", "Multilingual", "Portuguese", "SIM")
        val german = BenchmarkIntelligenceQuestion("de", "multilingual-3", "Multilingual", "German", "NEIN")
        for (version in BenchmarkAnswerContract.LEGACY_VERSION..BenchmarkAnswerContract.VERSION) {
            for (invalid in listOf("S\u0131M", "\u017fIM", "S\u0130M")) {
                val observation = benchmarkQuestionAnswerObservation(portuguese, invalid, false, version, true)
                assertEquals(false, observation.semanticValueMatch)
                assertEquals(false, observation.originalValueGrade)
            }
            for (invalid in listOf("NE\u0131N", "NE\u0130N")) {
                val observation = benchmarkQuestionAnswerObservation(german, invalid, false, version, true)
                assertEquals(false, observation.semanticValueMatch)
                assertEquals(false, observation.originalValueGrade)
            }
            assertEquals(true, benchmarkQuestionAnswerObservation(portuguese, "SiM", false, version, true).semanticValueMatch)
            assertEquals(true, benchmarkQuestionAnswerObservation(german, "NeIn", false, version, true).semanticValueMatch)
        }
    }
}
