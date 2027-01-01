package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.agent.SubjectContext
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAnswerGuidanceTest {
    @Test fun everyModeAddsRelevantContextWithoutOverridingExplicitFormats() {
        val question = "Explain how public transit changed the city."
        val ordered = IntelligenceEffort.orderedLevels
        val guidance = ordered.map { effort ->
            val detail = ResponseDetail.forEffort(effort)
            assertEquals("", SubjectContext.writer("Return only a JSON object about transit", effort, detail, false))
            assertEquals("", SubjectContext.writer("Briefly explain public transit", effort, detail, false))
            SubjectContext.writer(question, effort, detail, false).substringBefore(". Include only")
        }
        assertEquals(7, guidance.distinct().size)
        assertTrue(guidance.zipWithNext().all { (earlier, later) -> later.startsWith(earlier) })
        assertTrue("community accounts" in guidance.last() && "unverified theories" in guidance.last())
        assertFalse("community accounts" in guidance[5])
    }

    @Test fun factualCoverageAndExplicitDetailSurviveAllSevenSearchRoutes() {
        val task = "Is Orion Example dead?"
        for (voice in listOf(false, true)) {
            val prompts = IntelligenceEffort.orderedLevels.map { effort ->
                val detail = ResponseDetail.forNewMessage(effort, null, voice)
                val search = AdaptiveWebSearch.forEffort(effort, answerDetail = detail)
                fun guide(text: String) = SearchAnswerGuidance.forTurn(SearchEvidenceContract.resolve(text, search, emptyList()), detail)
                assertTrue(effort.name, "one to three sentences" in guide("Briefly explain tides"))
                val expanded = guide("Explain tides in detail")
                assertFalse(effort.name, "one to three sentences" in expanded)
                assertTrue(effort.name, "Do not describe previews" in expanded)
                val text = guide(task)
                assertEquals(effort.name, effort.rank <= IntelligenceEffort.FAST.rank, "one to three sentences" in text)
                text
            }
            assertEquals(7, prompts.distinct().size)
        }
    }

    @Test fun neutralHigherModesGetDistinctMobileLayouts() {
        val layouts = listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA).map { effort ->
            val contract = SearchEvidenceContract.resolve("Is Orion Example dead?", AdaptiveWebSearch.forEffort(effort), emptyList())
            val short = SearchAnswerGuidance.forTurn(contract, ResponseDetail.CONCISE)
            assertFalse("Fact | Detail" in short || "Date | Event" in short)
            SearchAnswerGuidance.forTurn(contract, ResponseDetail.NORMAL)
        }
        assertTrue("Fact | Detail" in layouts[0])
        assertTrue("Date | Event" in layouts[1])
        assertTrue("Date | Event" in layouts[2] && "Fact | Detail" in layouts[2])
    }

    @Test fun editorialLayoutsAvoidRepeatedFactsAndRespectMobileWidth() {
        fun guidance(effort: IntelligenceEffort, detail: ResponseDetail, capacity: Int = 24_000) =
            SearchAnswerGuidance.forTurn(SearchEvidenceContract.resolve("Compare reports about the event", AdaptiveWebSearch.forEffort(effort), emptyList()), detail, capacity)
        assertTrue("Keep comparison tables narrow" in guidance(IntelligenceEffort.PRO, ResponseDetail.NORMAL))
        val ultra = guidance(IntelligenceEffort.ULTRA, ResponseDetail.NORMAL)
        assertTrue("Do not repeat the same findings" in ultra)
        assertTrue("introduce each visual subject in the relevant passage" in ultra)
        assertFalse("Keep tables narrow" in guidance(IntelligenceEffort.ULTRA, ResponseDetail.CONCISE))
        assertFalse("Keep tables narrow" in guidance(IntelligenceEffort.ULTRA, ResponseDetail.NORMAL, 3_500))
    }

    @Test fun instantDefaultsToShortAnswersButPreservesRequestedDetail() {
        val contract = SearchEvidenceContract.resolve("What happened at the conference?", AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT), emptyList())
        val normal = SearchAnswerGuidance.forTurn(contract, ResponseDetail.NORMAL)
        assertTrue("one to three sentences" in normal)
        assertTrue("stop when the question is answered" in normal)
        assertFalse("one to three sentences" in SearchAnswerGuidance.forTurn(contract, ResponseDetail.DETAILED))
    }

    @Test fun onlyTheShortRouteLimitsTheNumberOfSentences() {
        val limit = "one to three sentences"
        assertTrue(limit in SearchAnswerGuidance.forAnswer(true, IntelligenceEffort.INSTANT))
        for (effort in listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            assertFalse(limit in SearchAnswerGuidance.forAnswer(false, effort))
            assertTrue(limit in SearchAnswerGuidance.forAnswer(false, effort, ResponseDetail.CONCISE))
        }
    }

    @Test fun eachHigherLevelAsksForMoreContextAndNoneAsksForReadingNotes() {
        val levels = listOf(IntelligenceEffort.BALANCED, IntelligenceEffort.DEEP, IntelligenceEffort.PRO).map { SearchAnswerGuidance.forAnswer(false, it) }
        assertEquals(3, levels.distinct().size)
        assertTrue(levels.all { "Do not describe previews" in it })
        assertEquals(levels.last(), SearchAnswerGuidance.forAnswer(false, IntelligenceEffort.ULTRA))
    }

    /** Reasoning was on for these levels, yet the model spent only a few tokens on it. The request now names the work. */
    @Test fun higherLevelsAreAskedToCompareTheSourcesBeforeWriting() {
        val step = "Before writing, work through the sources privately"
        fun guidance(effort: IntelligenceEffort, detail: ResponseDetail, capacity: Int = 24_000) =
            SearchAnswerGuidance.forTurn(SearchEvidenceContract.resolve("Compare ceramic and steel turbines", AdaptiveWebSearch.forEffort(effort), emptyList()), detail, capacity)
        for (effort in IntelligenceEffort.orderedLevels) {
            for (detail in listOf(ResponseDetail.NORMAL, ResponseDetail.DETAILED)) {
                assertEquals("$effort $detail", effort.rank >= IntelligenceEffort.DEEP.rank, step in guidance(effort, detail))
            }
            assertFalse(step in guidance(effort, ResponseDetail.CONCISE))
            // A small context keeps its room for the sources.
            assertFalse(step in guidance(effort, ResponseDetail.NORMAL, 3_500))
        }
    }

    @Test fun focusedHigherModesPreserveDecisiveFactsWithoutForcingUnrequestedLength() {
        for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val guidance = SearchAnswerGuidance.forAnswer(true, effort, ResponseDetail.NORMAL)
            assertTrue("full supported event date" in guidance)
            assertFalse("one to three sentences" in guidance)
            assertTrue("one to three sentences" in SearchAnswerGuidance.forAnswer(true, effort, ResponseDetail.CONCISE))
        }
    }
}
