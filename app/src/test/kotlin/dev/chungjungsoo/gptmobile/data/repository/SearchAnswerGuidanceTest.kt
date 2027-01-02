package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffortController
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffortController.ProfileWorkers
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.agent.SubjectContext
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.AutomaticEditorialPhotos
import dev.chungjungsoo.gptmobile.data.agent.tool.SearchEvidenceContract
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAnswerGuidanceTest {
    // Start at the UI position. MEDIUM is persisted after ULTRA, so enum iteration
    // or using the rank of the selected value for expectations could hide a swap.
    @Test fun instantSliderRoute() = checkRoute(0, IntelligenceEffort.INSTANT, 0, 512, 0, ProfileWorkers.PRIMARY_ONLY)

    @Test fun fastSliderRoute() = checkRoute(1, IntelligenceEffort.FAST, 4_000, 1_024, 0, ProfileWorkers.STANDARD)

    @Test fun mediumSliderRoute() = checkRoute(2, IntelligenceEffort.MEDIUM, 16_000, 3_072, 0, ProfileWorkers.STANDARD)

    @Test fun highSliderRoute() = checkRoute(3, IntelligenceEffort.BALANCED, 32_000, 4_096, 1, ProfileWorkers.STANDARD)

    @Test fun extraHighSliderRoute() = checkRoute(4, IntelligenceEffort.DEEP, 64_000, 16_384, 2, ProfileWorkers.STANDARD)

    @Test fun proSliderRoute() = checkRoute(5, IntelligenceEffort.PRO, 256_000, 32_768, 3, ProfileWorkers.PRIMARY_ONLY)

    @Test fun ultraSliderRoute() = checkRoute(6, IntelligenceEffort.ULTRA, 1_000_000, 32_768, 8, ProfileWorkers.TEAM_ELIGIBLE)

    private fun checkRoute(stop: Int, expected: IntelligenceEffort, reasoning: Int, output: Int, photos: Int, workers: ProfileWorkers) {
        val effort = IntelligenceEffort.fromSlider(stop, ultraEnabled = true)
        assertEquals(expected, effort)
        assertEquals(reasoning, effort.reasoningCeiling)
        assertEquals(workers, IntelligenceEffortController.profileWorkers(effort, explicitPlan = false, resumed = false, requiredPreparation = false))
        val detail = ResponseDetail.forNewMessage(effort, null)
        val budget = effort.budget.generation(131_072, 65_536, 512, concise = detail == ResponseDetail.CONCISE, detailed = detail == ResponseDetail.DETAILED)
        assertEquals(output, budget.second)
        val question = "Explain the impact of urban design on transit."
        assertEquals(SubjectContext.guidance(expected), SubjectContext.writer(question, effort, detail, false))
        assertEquals("", SubjectContext.writer("Return only a JSON object about transit", effort, detail, false))
        val search = AdaptiveWebSearch.forEffort(effort, answerDetail = detail)
        val brief = SearchEvidenceContract.resolve("Briefly explain tides", search, emptyList())
        assertTrue("one to three sentences" in SearchAnswerGuidance.forTurn(brief, detail))
        val place = "Banff National Park"
        val sources = listOf("one.org", "two.org").map { domain ->
            buildJsonObject {
                put("url", "https://$domain/place")
                put("title", place)
            }
        }
        val task = "Tell me about $place"
        val plan = AutomaticEditorialPhotos.plan(task, sources, effort)
        val count = plan?.let { it.getValue("subjects").jsonArray.size * it.getValue("per_subject").toString().toInt() } ?: 0
        assertEquals(photos, count)
        assertNull(AutomaticEditorialPhotos.plan("$task. No photos", sources, effort))
        assertNull(AutomaticEditorialPhotos.plan(task, sources.take(1), effort))
    }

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

    @Test fun shortFactualLookupsDoNotRequireReportHeadingsOrDuplicateTables() {
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val contract = SearchEvidenceContract.resolve("Is Orion Example dead?", AdaptiveWebSearch.forEffort(effort), emptyList())
            val normal = SearchAnswerGuidance.forTurn(contract, ResponseDetail.forEffort(effort))
            assertTrue("Start with the answer in a short paragraph" in normal)
            assertTrue("longer report" in normal && "long explanations in prose" in normal)
            assertTrue("generic confidence labels" in normal)
            assertTrue("For this single fact use prose" in normal)
            assertTrue("report review instructions" in normal)
            assertFalse("longer report" in SearchAnswerGuidance.forTurn(contract, ResponseDetail.CONCISE))
        }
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

    @Test fun reactionCoverageKeepsSpeculationSeparateFromFindings() {
        val task = "Is Orion Example dead?"
        val leads = listOf(
            buildJsonObject {
                put("url", "https://example.org/obituary")
                put("title", "Wrestler Orion Example dies aged 71")
            }
        )
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val plan = SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), leads)
            val writer = SearchAnswerGuidance.forTurn(plan, ResponseDetail.DETAILED)
            assertTrue("coworker accounts" in writer && "fan views" in writer && "Label speculation" in writer)
            assertFalse("coworker accounts" in SearchAnswerGuidance.forTurn(plan, ResponseDetail.CONCISE))
            if (effort == IntelligenceEffort.ULTRA) assertTrue("first without comparative evidence" in writer)
        }
    }

    @Test fun publicDevelopmentsCarryCommunityCoverageThroughTheWriter() {
        val task = "What happened in the Orion Transit strike and how did service change?"
        val leads = listOf(
            buildJsonObject {
                put("url", "https://local.example/report")
                put("title", "Orion Transit strike disrupts service as workers walk out")
            }
        )
        for (effort in IntelligenceEffort.orderedLevels) {
            val plan = SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), leads)
            assertEquals(effort.name, effort.isProOrUltra, plan.eventReactions)
            if (!effort.isProOrUltra) continue
            assertTrue(plan.discoveryDirections.none { "death" in it || "police report" in it })
            val writer = SearchAnswerGuidance.forTurn(plan, ResponseDetail.NORMAL)
            assertFalse("death" in writer || "tributes" in writer)
            assertTrue("community" in writer && "firsthand" in writer)
            val concise = SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort, answerDetail = ResponseDetail.CONCISE), leads)
            assertFalse(concise.eventReactions)
            assertFalse(concise.discoveryDirections.any { "community reactions" in it })
        }
    }
}
