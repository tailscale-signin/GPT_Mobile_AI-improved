package dev.chungjungsoo.gptmobile.data.research.delivery

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegateFailureKind
import dev.chungjungsoo.gptmobile.data.agent.tool.DelegateGenerationException
import dev.chungjungsoo.gptmobile.data.model.ResearchReportDetail
import dev.chungjungsoo.gptmobile.data.research.ResearchClaim
import dev.chungjungsoo.gptmobile.data.research.ResearchQuestion
import dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot
import dev.chungjungsoo.gptmobile.data.research.ResearchSource
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** On 28 December 2026 a report stopped at its output limit and every written paragraph was thrown away. */
class ResearchTruncatedReportTest {
    private val task = "Benefits of hydrogen inhalation"
    private val quote = "Hydrogen inhalation shortened recovery in the trial of 20 participants."
    private val trial = ResearchSource("S1", "https://example.org/trial", "Hydrogen inhalation after surgery", status = "Read", passage = "$quote Follow-up was short.", retrievalQuality = "FULL_TEXT")
    private val lead = ResearchSource("S2", "https://example.org/lead", "Hydrogen inhalation in older adults", status = "Metadata only", retrievalQuality = "METADATA")

    private fun packet(complete: Boolean = true, questions: List<ResearchQuestion> = emptyList(), sources: List<ResearchSource> = listOf(trial, lead), claims: List<ResearchClaim> = emptyList()) =
        ResearchDeliveryPacket.build(ResearchSnapshot(task, sources = sources, complete = complete, questionPlan = questions, claims = claims), ResearchReportDetail.DETAILED)

    private fun limited(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow<ProviderEvent> {
            throw DelegateGenerationException(DelegateFailureKind.OUTPUT_LIMIT, "The model reached its output limit", 1, 1, 2, false, partialText = text, transportComplete = true)
        }
    }

    private fun writing(text: String) = object : AgentProviderSession {
        override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flow {
            emit(ProviderEvent.TextDelta(text))
            emit(ProviderEvent.Completed)
        }
    }

    @Test fun finishedParagraphsSurviveAndOnlyMissingSectionsAreWritten() = runTest {
        val packet = packet()
        val written = "## ${packet.sections[0]}\n\nIndependent review is not available. $quote [S1]"
        val cut = "$written\n\n## ${packet.sections[1]}\n\nThis paragraph was still being wri"
        val instructions = mutableListOf<String>()
        val saved = linkedMapOf<String, String>()
        val session = ResearchDeliverySession(
            limited(cut),
            { packet },
            expectResearch = true,
            loadSections = { saved.toMap() },
            saveSection = { _, heading, body -> saved[heading] = body }
        ) { instruction, _ ->
            instructions += instruction
            val headings = Regex("in order: (.+?)\\. Use the exact headings").find(instruction)?.groupValues?.get(1)?.split("; ")
            if (headings == null) limited(cut) else writing(headings.joinToString("\n\n") { "## $it\n\n$quote [S1]" })
        }
        val events = session.streamRound(emptyList(), emptyList()).toList()
        val report = events.filterIsInstance<ProviderEvent.TextDelta>().joinToString("") { it.text }
        assertTrue(report, report.contains(written.substringAfter("\n\n")))
        assertFalse("A paragraph cut by the limit is not shown", report.contains("still being wri"))
        assertFalse(events.any { it is ProviderEvent.Failed && it.errorCode == "RESEARCH_WRITER_FAILED" })
        val chapters = instructions.filter { "Write ONLY the following report sections" in it }
        assertTrue(chapters.isNotEmpty())
        assertFalse("A finished section is not paid for twice", chapters.any { "in order: ${packet.sections[0]}" in it })
        assertTrue(packet.sections.drop(1).all { it in saved.keys })
    }

    @Test fun aLimitBeforeTheFirstParagraphStillDeliversSavedEvidence() = runTest {
        val events = ResearchDeliverySession(limited("## Executive findings"), { packet() }, expectResearch = true) { _, _ -> limited("## Executive findings") }
            .streamRound(emptyList(), emptyList()).toList()
        assertTrue(events.filterIsInstance<ProviderEvent.TextDelta>().single().text.contains(quote.take(40)))
        assertTrue(events.any { it is ProviderEvent.Failed && it.errorCode == "RESEARCH_WRITER_FAILED" })
    }

    @Test fun theSavedEvidenceReportIsShortAndReadable() {
        val questions = dev.chungjungsoo.gptmobile.data.research.suggestResearchQuestions(task)
        val junk = ResearchSource("S3", "https://example.org/junk", "Hydrogen inhalation index", status = "Read", retrievalQuality = "FULL_TEXT", passage = "Financial & competing interests disclosure. The authors have no relevant affiliations or financial involvement with any organization or entity with a financial interest in the subject matter. No writing assistance was utilized in the production of this manuscript.")
        val escaped = lead.copy(title = "Fraction of inspired hydrogen (FiH&lt;sub&gt;2&lt;/sub&gt;) for inhalation")
        val text = ResearchDeliveryValidator.fallback(packet(complete = false, questions = questions, sources = listOf(trial, junk, escaped)))
        // The subject is in the title. It is not repeated for every open question.
        assertTrue(text, text.contains("- What does the strongest evidence show?\n- Where do sources disagree?"))
        assertTrue(text, text.contains("“$quote Follow-up was short.”"))
        assertTrue(text, text.contains("**Hydrogen inhalation index** [S3]\n\n  The saved text has no usable findings."))
        assertFalse(text.contains("affiliations"))
        assertTrue(text, text.contains("- Fraction of inspired hydrogen (FiH2) for inhalation [S2]"))
        assertFalse(text.contains("&lt;"))
        assertTrue(text.contains("Partial coverage"))
    }

    @Test fun aSourceReviewedAsUnrelatedIsLeftOut() {
        val unrelated = trial.copy(id = "S4", url = "https://example.org/storage", title = "Hydrogen storage and inhalation hazards", passage = "Nickel is of particular interest because hydrogen dissociates on it. Inhalation was not studied.")
        val claim = ResearchClaim(
            "Nickel dissociates hydrogen",
            "S4",
            quote = "Nickel is of particular interest because hydrogen dissociates on it.",
            sourceVersion = dev.chungjungsoo.gptmobile.data.research.capturedResearchVersion(unrelated),
            verdict = "Supported",
            questionId = "Q1",
            relevance = "Irrelevant",
            exactQuoteVerified = true
        )
        val packet = packet(sources = listOf(trial, unrelated), claims = listOf(claim))
        assertEquals(listOf("S1"), packet.studies.map { it.id })
    }
}
