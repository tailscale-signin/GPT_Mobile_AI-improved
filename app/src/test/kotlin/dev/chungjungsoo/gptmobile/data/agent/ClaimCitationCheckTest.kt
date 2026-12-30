package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import dev.chungjungsoo.gptmobile.data.repository.UltraSearchEvidence
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaimCitationCheckTest {
    @Test fun deletingAnEntireSupportedFindingIsARegression() {
        val original = "$first [S1]\n$second [S2]"
        assertTrue(ClaimCitationCheck.losesSupportedFinding(original, "$second [S2]", sources))
        assertEquals(false, ClaimCitationCheck.losesSupportedFinding(original, original, sources))
    }

    @Test fun tableRowsRequireSupportingFigures() {
        val evidence = listOf(record("S1", "https://news.example/report", "Orion died aged 71."))
        for (citation in listOf("[S1]", "[report](https://news.example/report)", "https://news.example/report")) {
            assertTrue(ClaimCitationCheck.inspect("|Orion died|aged 71|$citation|", evidence).isEmpty())
        }
        assertTrue(ClaimCitationCheck.inspect("| Orion died | aged 72 [S1] |", evidence).isNotEmpty())
        assertTrue(ClaimCitationCheck.inspect("| Orion died | aged 71 |", evidence).isNotEmpty())
    }

    @Test fun shortHeadlinesAndTextOnlyRowsKeepTheirCitationChecks() {
        val evidence = listOf(record("S1", medical, "Orion died."))
        for (text in listOf("Orion dies", "| Orion | died |", "| Orion | dies |")) {
            assertEquals("CLAIM_CITATION_MISSING", ClaimCitationCheck.inspect(text, evidence).single().reason)
            assertTrue(ClaimCitationCheck.inspect("$text [S1]", evidence).isEmpty())
        }
        assertTrue(ClaimCitationCheck.inspect("| Person | Status |", evidence).isEmpty())
    }

    @Test fun nearbyCitationsDoNotLeakAcrossParagraphsOrPastAnotherSource() {
        val evidence = listOf(record("S1", medical, "Orion died."), record("S2", inquiry, "Vega died."))
        val lead = "Note. ".repeat(3000)
        assertTrue(ClaimCitationCheck.inspect("${lead}Orion died. Note. Details [S1]", evidence).isEmpty())
        for (ending in listOf("\nDetails [S1]", " Details [S2]. Details [S1]")) {
            assertEquals("CLAIM_CITATION_MISSING", ClaimCitationCheck.inspect("Orion died.$ending", evidence).single().reason)
        }
    }

    @Test fun equivalentTensePreservesNumbersAndNegation() {
        val evidence = listOf(record("S1", "https://news.example/report", "Orion died aged 71."))
        assertTrue(ClaimCitationCheck.inspect("Orion dies aged 71 [S1]", evidence).isEmpty())
        assertTrue(ClaimCitationCheck.inspect("Orion dies aged 72 [S1]", evidence).isNotEmpty())
        assertTrue(ClaimCitationCheck.inspect("Orion did not die aged 71 [S1]", evidence).isNotEmpty())
    }

    private val medical = "https://wire.example/medical"
    private val inquiry = "https://wire.example/inquiry"
    private val first = "The examiner reported a heart attack."
    private val second = "The investigation found no evidence of wrongdoing."
    private val sources = listOf(record("S1", medical, first), record("S2", inquiry, second))

    private fun record(id: String, url: String, passage: String, kind: String = "PAGE_EXCERPT") =
        SearchEvidenceSource.capture(id, url, passage, passage, kind, true, "[$id] $url\n$passage")

    private fun gaps(text: String) = ClaimCitationCheck.inspect(text, sources).map { it.reason }

    @Test fun aSharedPublisherCannotStandInForTheArticleSupportingTheSecondClause() {
        val joint = "The examiner reported a heart attack, and the investigation found no evidence of wrongdoing."
        assertEquals(listOf("CLAIM_PASSAGE_MISMATCH"), gaps("$joint ([Wire]($medical))"))
        assertEquals(emptyList<String>(), gaps("$joint [S1] [S2]"))
        assertTrue(gaps("$first ([Wire]($medical))\n\n$second ([Wire]($inquiry))").isEmpty())
    }

    @Test fun aMissingCitationAndAnUnseenLinkDoNotBorrowSupportFromAnEarlierSentence() {
        assertEquals(listOf("CLAIM_CITATION_MISSING"), gaps("$first [S1] $second"))
        assertEquals(listOf("CLAIM_SOURCE_UNKNOWN"), gaps("$first [S1] $second [old](https://wire.example/yesterday)"))
        assertEquals(listOf("CLAIM_PASSAGE_MISMATCH"), gaps("$first [S1] $second [S1]"))
        assertTrue(gaps("$first [S1] $second [S2]").isEmpty())
    }

    @Test fun numbersAndPolarityAreBoundToTheCitedPassage() {
        val text = "The trial enrolled 120 participants."
        val study = listOf(record("S1", medical, text))
        assertTrue(ClaimCitationCheck.inspect("$text [S1]", study).isEmpty())
        assertEquals("CLAIM_PASSAGE_MISMATCH", ClaimCitationCheck.inspect("The trial enrolled 210 participants. [S1]", study).single().reason)
        assertEquals(listOf("CLAIM_PASSAGE_MISMATCH"), gaps("The investigation found evidence of wrongdoing. [S2]"))
    }

    @Test fun titleAndUrlAloneDoNotEstablishClaimSupport() {
        val onlyTitle = listOf(record("S1", medical, first, "DISCOVERY_ONLY"))
        assertEquals("CLAIM_PASSAGE_MISMATCH", ClaimCitationCheck.inspect("$first [S1]", onlyTitle).single().reason)
        assertTrue(ClaimCitationCheck.inspect(first, emptyList()).isEmpty())
    }

    @Test fun aCitationCoversItsWholeSentenceAndSupportedSentencesBeforeIt() {
        // One link after the last clause used to leave the first clause without a source.
        assertTrue(gaps("The examiner reported a heart attack; the investigation found no evidence of wrongdoing [S1][S2]").isEmpty())
        // The link at the end of a paragraph covers an earlier sentence only when its own source supports it.
        val both = listOf(record("S1", medical, "$first $second"), record("S2", inquiry, second))
        assertTrue(ClaimCitationCheck.inspect("$first $second [S1]", both).isEmpty())
        assertEquals("CLAIM_CITATION_MISSING", ClaimCitationCheck.inspect("$first $second [S2]", both).single().reason)
        assertEquals(listOf("CLAIM_CITATION_MISSING"), gaps("$second [S2] $first"))
    }

    @Test fun abbreviationsDoNotEndASentence() {
        val clock = listOf(record("S1", medical, "Medics arrived at 9:51 a.m. at the home of Gov. Example."))
        assertTrue(ClaimCitationCheck.inspect("Medics arrived at 9:51 a.m. at the home of Gov. Example. [S1]", clock).isEmpty())
    }

    @Test fun aReportsOwnPublicationYearCompletesAFullDateOnly() {
        val passage = "Orion Example died on July 24 at age 71."
        fun report(date: String) = listOf(SearchEvidenceSource.capture("S1", medical, passage, passage, "PAGE_EXCERPT", true, "[S1] $medical\nReported publication date: $date\n$passage"))
        assertTrue(ClaimCitationCheck.inspect("Orion Example died on July 24, 2025, at age 71. [S1]", report("2025-07-25")).isEmpty())
        assertEquals(1, ClaimCitationCheck.inspect("Orion Example died on July 24, 2024, at age 71. [S1]", report("2025-07-25")).size)
        assertEquals(1, ClaimCitationCheck.inspect("Orion Example died on July 24, 2025, at age 72. [S1]", report("2025-07-25")).size)
        assertEquals(1, ClaimCitationCheck.inspect("Orion Example died at age 71 with 2025 fans. [S1]", report("2025-07-25")).size)
    }

    @Test fun publicationMetadataCannotChangeAnExplicitEventDate() {
        val passage = "Orion Example died on July 24, 2024 at age 71."
        val report = listOf(SearchEvidenceSource.capture("S1", medical, passage, passage, "PAGE_EXCERPT", true, "[S1] $medical\nReported publication date: 2025-07-25\n$passage"))
        assertTrue(ClaimCitationCheck.inspect("$passage [S1]", report).isEmpty())
        for (wrong in listOf(passage.replace("2024", "2025"), passage.replace("July", "June"))) {
            assertEquals("CLAIM_PASSAGE_MISMATCH", ClaimCitationCheck.inspect("$wrong [S1]", report).single().reason)
        }
    }

    @Test fun aCorrectionCannotSwapAValidCitationForAnUnrelatedArticle() {
        assertEquals(false, ClaimCitationCheck.acceptableCorrection("$first [S1]", "$first [S2]", sources))
    }

    @Test fun aCorrectionMayKeepOldGapsButNotLoseSupportOrAddUnsupportedStatements() {
        val old = "Reviewers praised its unusually careful documentation."
        val draft = "The examiner reported a stroke. [S1] $second [S2] $old"
        fun accepted(after: String, before: String = draft) = ClaimCitationCheck.acceptableCorrection(before, after, sources)
        assertTrue(accepted("$first [S1] $second [S2] $old"))
        // Splitting one sentence, or removing a weak one together with its link, is not a loss.
        assertTrue(accepted("$first [S1] $old"))
        assertTrue(accepted("$first [S1] $second [S2] The cause of the earlier illness is not clear from these reports."))
        // A supported statement keeps its link. New statements, figures and addresses need a source.
        assertEquals(false, accepted("$first [S1] $second $old"))
        assertEquals(false, accepted("$first $second"))
        assertEquals(false, accepted("$first [S1] $second [S2] $old The family announced a new foundation in his name."))
        assertEquals(false, accepted("The examiner reported a heart attack after 40 minutes. [S1] $second [S2]"))
        assertEquals(false, accepted("$first [S1] $second [old](https://wire.example/yesterday) $old"))
    }

    @Test fun newUnsupportedTextualClaimsCannotPassCorrectionValidation() {
        val draft = "$first [S1] $second [S2]"
        val addition = "The committee approved a nationwide suspension."
        val corrected = "$draft $addition [S1]"
        assertEquals(listOf("CLAIM_PASSAGE_MISMATCH"), gaps(corrected))
        assertEquals(false, ClaimCitationCheck.acceptableCorrection(draft, corrected, sources))
        assertEquals(false, ClaimCitationCheck.acceptableCorrection(draft, "Summary unavailable.", sources))
    }

    @Test fun recoveryMustKeepSupportingPassagesNotJustTheirUrls() {
        val body = "$first $second"
        fun page(text: String, excerpt: String) =
            SearchEvidenceSource.capture("S1", medical, text, excerpt, "PAGE_EXCERPT", true, excerpt)
        val before = listOf(page(body, first))
        assertTrue(UltraSearchEvidence.retainsPagePassages(before, listOf(page(body, body))))
        assertTrue(UltraSearchEvidence.retainsPagePassages(before, listOf(page("Introduction. $body", first))))
        assertEquals(false, UltraSearchEvidence.retainsPagePassages(before, listOf(page(body, second))))
        assertEquals(false, UltraSearchEvidence.retainsPagePassages(before, listOf(page(second, second))))
    }

    @Test fun directAnswersStreamUnchangedAndReportTheGapExactlyOnceBeforeCompletion() = runBlocking {
        val draft = "$first [S1] $second"
        val events = draft.chunked(3).map { ProviderEvent.TextDelta(it) }
        val delegate = object : AgentProviderSession {
            override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(*events.toTypedArray(), ProviderEvent.Completed)
        }
        val response = DirectCitationSession(delegate) { sources }.streamRound(emptyList(), emptyList()).toList()
        assertEquals(events + ProviderEvent.Notice(ClaimCitationCheck.NOTICE, true) + ProviderEvent.Completed, response)
    }
}
