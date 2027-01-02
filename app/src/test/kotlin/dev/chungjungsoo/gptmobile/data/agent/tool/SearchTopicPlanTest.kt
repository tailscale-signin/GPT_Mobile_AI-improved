package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTopicPlanTest {
    @Test fun generatedFiltersFitWithoutOverwritingUserBoundariesOrRejectingTheQuery() {
        val exclusions = listOf("publisher.example", "other.example")
        for (field in listOf("includeDomains", "excludeDomains")) {
            val original = buildJsonObject {
                put(field, kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("approved.example"))))
                put("recencyDays", 7)
            }
            val next = SearchTopicPlan.followUp(original, "new evidence", exclusions)
            assertEquals(original, next.filterKeys { it != "query" })
            assertEquals(original, SearchTopicPlan.followUp(original, "more", prefer = exclusions).filterKeys { it != "query" })
        }
        val unrestricted = buildJsonObject {}
        for (query in listOf("a".repeat(600), List(75) { "word" }.joinToString(" "))) {
            assertEquals(buildJsonObject { put("query", query) }, SearchTopicPlan.followUp(unrestricted, query, exclusions))
        }
        assertFalse("excludeDomains" in SearchTopicPlan.followUp(unrestricted, "valid", listOf("host/path", "bad domain")))
        assertTrue("excludeDomains" in SearchTopicPlan.followUp(unrestricted, "valid", exclusions))
        assertTrue("includeDomains" in SearchTopicPlan.followUp(unrestricted, "valid", prefer = exclusions))
    }

    @Test fun broaderPublicEventsGetRelevantInterviewsAndImpactWithoutObituarySearches() {
        val task = "What happened in the Orion Transit strike and how did service change?"
        val initial = listOf("original evidence", "service changes")
        for (ultra in listOf(false, true)) {
            val topics = PublicEventResearch.developmentTopics(task, ultra, initial)
            assertEquals(initial, topics.take(2))
            assertTrue(topics.any { "firsthand" in it } && topics.any { "community" in it })
            assertEquals(ultra, topics.any { "earlier warnings" in it })
            assertTrue(topics.none { "death" in it || "medical" in it })
            val policy = AdaptiveWebSearch.forEffort(if (ultra) IntelligenceEffort.ULTRA else IntelligenceEffort.PRO)
            val planned = SearchEvidenceContract.resolve(task, policy, emptyList()).discoveryDirections
            assertTrue(planned.take(if (ultra) 8 else 6).any { "community" in it })
        }
        for (limited in listOf("What if there was a strike?", "Why did my phone launch an app?", "Explain the strike using official sources only", "Explain how gravity works")) {
            assertEquals(initial, PublicEventResearch.developmentTopics(limited, true, initial))
        }
    }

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

    @Test fun publicAccountsAreTargetedOnlyWhenRelevant() {
        fun row(title: String) = buildJsonObject { put("title", title) }
        val task = "Is Orion Example dead?"
        val person = "Orion Example"
        val reported = row("Legendary wrestler Orion Example dies at 71")
        assertTrue(PublicEventResearch.relevant(task, person, listOf(reported)))
        assertTrue(PublicEventResearch.relevant("How did fans react to the death of Orion Example?", null, listOf(reported)))
        assertFalse(PublicEventResearch.relevant(task, person, emptyList()))
        assertFalse(PublicEventResearch.relevant(task, person, listOf(row("Other wrestler dies at 71"))))
        assertFalse(PublicEventResearch.relevant(task, person, listOf(row("Orion Example server is dead"))))
        assertFalse(PublicEventResearch.relevant(task, person, listOf(reported, row("Orion Example death hoax, still alive"))))
        assertFalse(PublicEventResearch.relevant("Is my friend Orion Example dead?", person, listOf(reported)))
        assertFalse(PublicEventResearch.relevant("Fans of Orion Example after death, facts only", null, listOf(reported)))
    }

    @Test fun publicSearchWavesReachPeopleAndKeepReportInFirstWave() {
        for (ultra in listOf(false, true)) {
            val plan = PublicEventResearch.topics(ultra)
            assertEquals(if (ultra) 8 else 6, plan.distinct().size)
            assertTrue(plan.take(3).any { "filetype:pdf" in it })
            assertTrue(plan.any { "medical examiner" in it && "corrections" in it })
            assertTrue(plan.any { "family representative" in it })
            assertTrue(plan.any { "radio interview" in it && "denied" in it })
            assertTrue(plan.any { "friends coworkers" in it })
            assertTrue(plan.any { "fans" in it && "memorial" in it })
            assertEquals(ultra, plan.any { "forum" in it })
            assertEquals(ultra, plan.any { "former friend" in it && "before death" in it })
            assertEquals(plan, SearchTopicPlan.unsearched(plan, emptySet()))
            assertEquals(if (ultra) 5 else 3, plan.count(PublicEventResearch::reactionQuery))
        }
    }

    @Test fun retainEvidenceOfWarningPeersAndCommunityBeforeRepeatedObituaries() {
        val pages = listOf("confirmation", "medical findings", "another obituary", "local fans held a vigil", "colleague paid tribute", "radio host warned")
        val result = PublicEventResearch.diversify(pages) { it }
        assertEquals(pages.take(2), result.take(2))
        assertEquals(pages.toSet(), result.toSet())
        assertEquals("another obituary", result.last())
        assertEquals(pages, PublicEventResearch.diversify(pages) { "" })
    }

    @Test fun theBroadcastAndLocalReactionDoNotCompeteForTheSameSlot() {
        val topics = PublicEventResearch.topics(true)
        val broadcast = topics.first { "radio" in it }
        val local = topics.first { "fans" in it }
        val a = "The radio host warned listeners."
        val b = "Fans gathered for a vigil."
        assertTrue(PublicEventResearch.match(broadcast, a))
        assertTrue(PublicEventResearch.match(local, b))
        assertFalse(PublicEventResearch.match(broadcast, "Fans visited a shop before his death."))
        assertFalse(PublicEventResearch.match(broadcast, b))
        assertFalse(PublicEventResearch.match(local, a))
    }

    @Test fun naturalQuestionsFindAccountsWithoutSuggestingANameOrAnAngle() {
        fun row(title: String) = buildJsonObject { put("title", title) }
        val report = row("Wrestler Orion Example dies at 71")
        val neutral = "What happened to Orion Example?"
        for (task in listOf("How did Orion Example die?", "Tell me about the death of Orion Example", neutral)) {
            assertTrue(task, PublicEventResearch.relevant(task, null, listOf(report)))
        }
        assertFalse(PublicEventResearch.relevant(neutral, null, listOf(row("Wrestler Orion Example mourns the death of his father"))))
        assertFalse(PublicEventResearch.relevant("How did fictional Orion Example die?", null, listOf(report)))
        assertFalse(PublicEventResearch.relevant("How did Orion Example die? No speculation", null, listOf(report)))
    }
}
