package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTopicPlanTest {
    @Test fun deepStatusResearchStartsWithTheRecordAndChecksForLaterCorrections() {
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val topics = SearchTopicPlan.statusTopics(effort)
            assertTrue(topics.take(3).any { "filetype:pdf" in it })
            assertTrue(topics.any { "corrections" in it })
            assertTrue(topics.none { "career" in it || "fan reactions" in it })
        }
    }

    @Test fun repeatStatusLookupsCountEarlierEvidenceWithoutChargingUnrelatedDirections() {
        val task = "Is Orion Example dead?"
        val covered = SearchTopicPlan.statusTopics(IntelligenceEffort.DEEP).toMutableSet()
        for (effort in listOf(IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val contract = SearchEvidenceContract.resolve(task, AdaptiveWebSearch.forEffort(effort), emptyList())
            assertEquals(contract.discoveryDirections, SearchTopicPlan.unsearched(contract.discoveryDirections, setOf("unrelated subject")))
            val next = SearchTopicPlan.unsearched(contract.discoveryDirections, covered)
            if (effort == IntelligenceEffort.PRO) assertTrue(next.any { "filetype:pdf" in it })
            assertTrue(next.none { it in covered })
            covered.addAll(next)
            assertEquals(SearchTopicPlan.target(effort), covered.size)
            assertTrue(SearchTopicPlan.unsearched(contract.discoveryDirections, covered).isEmpty())
        }
    }

    @Test fun higherLevelsPlanMoreDifferentSearchesWithinTheirAllowance() {
        val searches = IntelligenceEffort.orderedLevels.map(SearchTopicPlan::target)
        assertEquals(listOf(0, 0, 0, 0, 3, 6, 8), searches)
        for (effort in IntelligenceEffort.orderedLevels) {
            val topics = SearchTopicPlan.statusTopics(effort)
            assertEquals(topics.size, SearchTopicPlan.unsearched(topics, emptySet()).size)
            // The first search can use four engines. Each later topic asks two.
            assertTrue(effort.title, 4 + SearchTopicPlan.target(effort) * SearchEngineShare.ENGINES_PER_TOPIC <= maxOf(4, effort.budget.searches))
        }
    }

    @Test fun upgradingStatusResearchReusesEveryCoveredAngleWithoutChargingItTwice() {
        val covered = mutableSetOf<String>()
        for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
            val plan = SearchTopicPlan.statusTopics(effort)
            assertTrue(effort.title, plan.containsAll(covered))
            val next = SearchTopicPlan.unsearched(plan, covered)
            assertEquals(effort.title, SearchTopicPlan.target(effort) - covered.size, next.size)
            covered += next
            assertEquals(effort.title, plan.toSet(), covered)
        }
        assertTrue(covered.any { "family representative" in it })
        assertTrue(covered.any { "medical examiner" in it })
        assertTrue(covered.any { "community" in it })
    }

    @Test fun everyKindOfResearchQuestionReachesItsLevelsNumberOfSearches() {
        val questions = listOf(
            "Is Orion Example dead?",
            "How does a ceramic turbine work and why does it crack?",
            "Compare ceramic and steel turbines",
            "best budget phones for travel photography",
            "Analyse de l’étude Orion"
        )
        for (question in questions) {
            for (effort in listOf(IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA)) {
                val contract = SearchEvidenceContract.resolve(question, AdaptiveWebSearch.forEffort(effort), emptyList())
                assertEquals("${effort.title}: $question", SearchTopicPlan.target(effort), contract.distinctSearches)
                assertEquals(contract.discoveryDirections, SearchTopicPlan.unsearched(contract.discoveryDirections, emptySet()))
            }
        }
        // A live value or a requested short answer still takes the quick route.
        for (question in listOf("Current weather in Toronto?", "Briefly, compare ceramic and steel turbines")) {
            assertEquals(question, 0, SearchEvidenceContract.resolve(question, AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA), emptyList()).distinctSearches)
        }
        // English topics are not added to a request in a language the plan does not know.
        assertTrue(SearchTopicPlan.researchTopics("東京の新しい地下鉄計画", emptyList()).isEmpty())
    }

    @Test fun aStatusQuestionSearchesItsSubjectInsteadOfRepeatingTheQuestion() {
        assertEquals("orion example official confirmation", SearchTopicPlan.query("is orion example dead?", "official confirmation"))
        assertEquals("Orion Example later findings", SearchTopicPlan.query("Has Orion Example passed away?", "later findings"))
        // Other requests keep their own words, because a constraint can be anywhere in them.
        val compound = "Is Orion Example dead? Explain what happened."
        assertEquals("$compound later findings", SearchTopicPlan.query(compound, "later findings"))
    }

    @Test fun repeatedAndNearlyIdenticalTopicsAreSearchedOnce() {
        val topics = listOf("official confirmation date timeline", "timeline date official confirmation", "family representative statement", "later findings")
        assertEquals(listOf("official confirmation date timeline", "family representative statement", "later findings"), SearchTopicPlan.unsearched(topics, emptySet()))
        assertEquals(listOf("later findings"), SearchTopicPlan.unsearched(topics, setOf("official confirmation date timeline", "family representative statement")))
    }

    @Test fun onlyPublishersThatFillTheListAreLeftOut() {
        fun rows(host: String, count: Int) = (1..count).map { buildJsonObject { put("url", "https://$host/$it") } }
        assertEquals(listOf("apnews.com"), SearchTopicPlan.crowded(rows("apnews.com", 5) + rows("www.reuters.com", 2) + rows("cnn.com", 1)))
        assertTrue(SearchTopicPlan.crowded(rows("cnn.com", 2)).isEmpty())
    }

    @Test fun savingSearchesTurnsTheExtraOnesOff() {
        val normal = SearchEvidenceContract.resolve("Is Orion Example dead?", AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA), emptyList())
        val saving = SearchEvidenceContract.resolve("Is Orion Example dead?", AdaptiveWebSearch.forEffort(IntelligenceEffort.ULTRA, rules = WebTurnRules(conserve = true)), emptyList())
        assertEquals(8, normal.distinctSearches)
        assertEquals(0, saving.distinctSearches)
        assertFalse(SearchEvidenceContract.resolve("What is the capital of France?", AdaptiveWebSearch.forEffort(IntelligenceEffort.INSTANT), emptyList()).distinctSearches > 0)
    }
}
