package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.research.researchHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncrementalEvidenceVerificationTest {
    private val statement = "The council approved 12 houses in 1930."
    private val unrelated = "The city built new drinking fountains."
    private fun record(id: String, passage: String, group: String = id) = CombinedEvidenceRecord(
        id,
        "https://example.org/$id",
        passage = passage,
        retrieval = "READABLE_PASSAGE",
        work = CombinedWorkIdentity(group, "https://example.org/$id")
    )

    @Test fun unchangedClaimsReuseChecksWhileRevisionsAndSourceBindingsRemainFresh() {
        val window = CombinedEvidenceVerifier.Window()
        val ledger = CombinedEvidenceLedger(listOf(record("a", statement), record("b", unrelated)))
        fun assess(id: String, text: String, current: CombinedEvidenceLedger = ledger) =
            CombinedEvidenceVerifier.assess(id, text, current, window = window)
        val first = assess("F1", statement)
        assertEquals(2, window.evaluations)
        val moved = assess("F3", statement)
        assertEquals(2, window.evaluations)
        assertEquals("F3", moved.edges.single().claimId)
        assertEquals(setOf("a"), first.supportingEvidenceIds)
        assess("F3", unrelated)
        assertEquals(4, window.evaluations)
        val additional = ledger.copy(records = ledger.records + record("c", statement.replace("12", "14")))
        val changed = assess("F1", statement, additional)
        assertEquals(5, window.evaluations)
        assertEquals("CONFLICTING_PASSAGES", changed.result)
        assertEquals(0, changed.supportScore)
        assertTrue(changed.material)
        assertEquals("UNVERIFIED", assess("F1", statement, ledger.copy(records = ledger.records.drop(1))).result)
        val tampered = ledger.records.first().copy(excerpts = listOf(CombinedEvidenceExcerpt("x", unrelated, researchHash(statement), "READABLE_PASSAGE")))
        assertEquals("UNVERIFIED", assess("F1", statement, CombinedEvidenceLedger(listOf(tampered))).result)
    }

    @Test fun citationsCannotBorrowSupportAndMirrorsCannotRaiseConfidence() {
        val ledger = CombinedEvidenceLedger(listOf(record("a", statement), record("b", unrelated), record("mirror", statement)))
        val supported = CombinedEvidenceVerifier.assess("c", statement, ledger, setOf("a"))
        assertEquals(2, supported.supportScore)
        assertEquals("PASSAGE_SUPPORTED", supported.claimClass)
        assertEquals(setOf("a", "mirror"), supported.supportingEvidenceIds)
        val wrong = CombinedEvidenceVerifier.assess("c", statement, ledger, setOf("b"))
        assertEquals("CITED_UNVERIFIED", wrong.result)
        assertEquals(0, wrong.supportScore)
        assertTrue(wrong.edges.any { it.evidenceId == "b" && it.relation == "DOES_NOT_ADDRESS" })
    }

    @Test fun verificationRejectsEditedSupportMapsScoresAndChangedRevisions() {
        val ledger = CombinedEvidenceLedger(listOf(record("a", statement)))
        val span = CombinedCoverageLink(0, statement.length, researchHash(statement))
        val assessed = CombinedEvidenceVerifier.assess("c", statement, ledger)
        val receipt = CombinedEvidenceVerifier.receipt(statement, "v1", "c", span, assessed)
        fun valid(row: CombinedVerificationReceipt) = CombinedEvidenceVerifier.validateReceipt(statement, "v1", ledger, row)
        assertTrue(valid(receipt))
        assertFalse(valid(receipt.copy(supportScore = 3)))
        assertFalse(valid(receipt.copy(supportingEvidenceIds = emptySet())))
        assertFalse(valid(receipt.copy(excerptDigests = emptyMap())))
        assertFalse(valid(receipt.copy(revisionId = "v2")))
        assertTrue(valid(receipt.copy(supportScore = null, claimClass = "", supportingEvidenceIds = emptySet())))
    }

    @Test fun directContradictionsStaySeparateFromContextDependentAdvice() {
        assertTrue(AnswerCompletionChecks.conflictingRecommendations("I recommend using the train. I do not recommend using the train."))
        assertTrue(AnswerCompletionChecks.conflictingRecommendations("We recommend Option B. We advise against Option B."))
        assertFalse(AnswerCompletionChecks.conflictingRecommendations("I recommend using the train when it rains. I do not recommend using the train if it snows."))
        assertFalse(AnswerCompletionChecks.conflictingRecommendations("I recommend Option A. I advise against Option B."))
    }

    @Test fun uncertainClaimsKeepTheirTypeWithoutClaimingSupport() {
        val rows = listOf("ESTIMATE" to "Approximately 200 tickets.", "ESTIMATE" to "About 400 seats.", "INFERENCE" to "This suggests later demand.", "UNKNOWN" to "Opened on May 20.", "UNKNOWN" to statement)
        for ((kind, text) in rows) {
            val checked = CombinedEvidenceVerifier.assess("c", text, CombinedEvidenceLedger())
            assertEquals(kind, checked.claimClass)
            assertEquals(0, checked.supportScore)
        }
    }
}
