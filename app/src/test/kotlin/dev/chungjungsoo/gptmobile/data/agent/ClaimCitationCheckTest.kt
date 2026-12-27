package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.network.SearchEvidenceSource
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaimCitationCheckTest {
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
