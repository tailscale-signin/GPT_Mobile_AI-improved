package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryLearning
import dev.chungjungsoo.gptmobile.data.rag.MemoryTopicEvidence
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistFeedRulesTest {
    private val team = requireNotNull(AssistSports.byName("Toronto Raptors"))
    private val auto = AssistPreferences(learning = true, autoTeams = true)
    private val now = 1_800_000_000_000L
    private val state = AssistFeedState().withPreferences(auto).addTeam(team, now - 10_000, 23, 12)
    private val follow = state.follows.single()

    private fun event(n: Int, score: String = "100–97") =
        AssistFinal("$n", "Raptors $score", "Final", "https://www.espn.com/game/$n", now - 5000 + n)

    @Test fun onlyAcceptedSpecificSearchesCanStartAnAutomaticFollow() {
        assertEquals(team, AssistFeedRules.candidate("When do the Raptors play next?"))
        for (text in listOf("> Raptors schedule", "never remember Raptors news", "Raptors news\nmore text", "Raptors news https://example.org", "Giants score", "not the Raptors")) {
            assertNull(text, AssistFeedRules.candidate(text))
        }
        assertTrue(AssistFeedState().addTeam(team, now, 1, 2).follows.isEmpty())
        assertEquals(state, state.addTeam(team, now, 3, 4))
        val muted = state.copy(follows = emptyList(), muted = listOf(team.name))
        assertEquals(muted, muted.addTeam(team, now, 2, 7))
        val cleared = muted.copy(muted = emptyList(), clearedAt = now)
        assertEquals(cleared, cleared.addTeam(team, now - 1L, 2, 7))
    }

    @Test fun finalCounterSurvivesReplayCorrectionOutOfOrderAndRestart() {
        val (first, card) = AssistFeedRules.games(follow, listOf(event(1), event(1), event(-10000)), null, now)
        assertEquals(listOf("1"), first.finals)
        val (fixed, revised) = AssistFeedRules.games(first, listOf(event(1, "101–97")), card, now)
        assertEquals(first, fixed)
        assertEquals("Raptors 101–97", revised?.title)
        val restored = Json.decodeFromString<AssistFollow>(Json.encodeToString(fixed))
        val (done, final) = AssistFeedRules.games(restored, listOf(event(3), event(1), event(2), event(4)), revised, now)
        assertEquals(listOf("1", "2", "3"), done.finals)
        assertTrue(done.finished)
        assertFalse(done.eligible(auto, now))
        assertTrue(final!!.id.endsWith("-3"))
        assertEquals(done to final, AssistFeedRules.games(done, listOf(event(4)), final, now))
        assertTrue(done.copy(pinned = true).eligible(auto, now))
    }

    @Test fun newsCannotAdvanceTheGameCounterAndHiddenCardsStayHidden() {
        val article = AssistSource("Raptors team news", "https://www.nba.com/team", "Raptors return to practice")
        val item = requireNotNull(AssistFeedRules.story(follow, listOf(article, article.copy(url = "https://www.nba.com/old")), now))
        assertEquals("news", item.kind)
        assertNull(AssistFeedRules.story(follow.copy(lastNews = item.id), listOf(article, article.copy(url = "https://www.nba.com/old")), now))
        val (same, card) = AssistFeedRules.games(follow, emptyList(), item, now)
        assertEquals(follow, same)
        val snapshot = state.copy(highlights = listOf(requireNotNull(card)))
        val memory = FactVaultSnapshot(enabled = true)
        assertEquals(listOf(item), snapshot.visible(now, memory).highlights)
        assertTrue(snapshot.copy(dismissed = listOf(item.id)).visible(now, memory).highlights.isEmpty())
        assertTrue(snapshot.visible(item.expires, memory).highlights.isEmpty())
        assertTrue(snapshot.visible(now, FactVaultSnapshot()).highlights.isEmpty())
        assertTrue(snapshot.withPreferences(auto.copy(news = false)).highlights.isEmpty())
        assertTrue(snapshot.withPreferences(auto.copy(learning = false)).visible(now, memory).highlights.isEmpty())
    }

    @Test fun forgettingASourceImmediatelyHidesEvenFinishedFollowsAndPreservesPinnedChoices() {
        val (finished, score) = AssistFeedRules.games(follow.copy(limit = 1), listOf(event(1)), null, now)
        assertTrue(finished.finished)
        val saved = state.copy(follows = listOf(finished), highlights = listOf(requireNotNull(score)))
        val pinned = saved.copy(follows = listOf(finished.copy(pinned = true)))
        val facts = FactVaultSnapshot(enabled = true)
        assertEquals(saved, saved.visible(now, facts.copy(suppressedMessages = setOf("personal:23:99"))))
        for (memory in listOf(facts.copy(suppressedChats = setOf(23)), facts.copy(suppressedMessages = setOf("personal:23:12")))) {
            assertTrue(saved.visible(now, memory).follows.isEmpty())
            assertTrue(saved.visible(now, memory).highlights.isEmpty())
            assertEquals(pinned, pinned.visible(now, memory))
            val manual = state.withoutForgottenSources(memory).addTeam(team, now)
            assertEquals(team.id, manual.follows.single().id)
            assertFalse(manual.follows.single().learned)
            assertEquals(manual, manual.visible(now, memory))
        }
    }

    @Test fun explicitFollowsAreIndependentOfMemoryAndAutomaticExpiry() {
        assertFalse(FactVaultSnapshot().permitsAssist())
        val memory = FactVaultSnapshot(enabled = true)
        assertTrue(memory.permitsAssist())
        assertFalse(memory.copy(settings = memory.settings.copy(sameChatOnly = true)).permitsAssist())
        assertFalse(follow.eligible(auto, now + 30 * ASSIST_DAY))
        assertFalse(follow.copy(paused = true).eligible(auto, now))
        assertTrue(follow.copy(pinned = true).eligible(AssistPreferences(), now + 60 * ASSIST_DAY))
        val manual = AssistFeedState().addTeam(team, now).follows.single()
        assertFalse(manual.learned)
        assertTrue(manual.eligible(AssistPreferences(), now))
    }

    @Test fun offersExpireAtLocalMidnightAndAreaChangesPurgeResults() {
        val zone = ZoneId.of("America/Toronto")
        val day = LocalDate.parse("2026-11-01")
        val instant = day.atStartOfDay(zone).toInstant().toEpochMilli()
        fun offer(text: String) = AssistNearby.card(AssistSource("Paper shop in The Junction", "https://www.papershop.com/deal", text), "The Junction, Toronto", true, instant, zone)
        val valid = requireNotNull(offer("20% off prints in The Junction, valid through November 1, 2026."))
        assertEquals(day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(), valid.expires)
        val unrelated = AssistSource("Paper shop in The Junction", "https://unrelated.example/sale", valid.detail)
        assertNull(AssistNearby.card(unrelated, "The Junction", true, instant, zone))
        assertNull(offer("20% off prints."))
        assertNull(offer("20% off prints until October 31, 2026"))
        assertNull(offer("20% off prints through November 1, 2026 at 4 pm"))
        assertNull(offer("20% off prints through February 30, 2027"))
        val prefs = auto.copy(nearby = true, area = "The Junction", deals = true)
        val local = state.withPreferences(prefs).copy(highlights = listOf(valid))
        assertTrue(local.withPreferences(prefs.copy(area = "The Annex")).highlights.isEmpty())
        assertTrue(local.withPreferences(prefs.copy(deals = false)).highlights.isEmpty())
        assertTrue(local.withPreferences(prefs.copy(nearby = false)).preferences.area.isEmpty())
    }

    @Test fun storeOpeningRequiresMatchingAreaAndDatedAnnouncement() {
        val zone = ZoneId.of("America/Toronto")
        val date = LocalDate.of(2026, 12, 3).atStartOfDay(zone).toInstant().toEpochMilli()
        fun opening(text: String) = AssistNearby.card(AssistSource("Cafe", "https://cafe.example.org", text), "Leslieville", false, date, zone)
        assertEquals("opening", opening("Our Leslieville bakery opens on 2026-12-06.")?.kind)
        assertNull(opening("Our Leslieville bakery is open on Sundays."))
        assertNull(opening("Our Leslieville opening on 2026-12-06 is postponed."))
        assertNull(opening("Our Toronto bakery opens on 2026-12-06."))
    }

    @Test fun deliveryIsRevisedWithoutRepeatedLinesAndKeepsItsIdentityThroughRestart() {
        val detail = "Raptors news Practice resumes this Friday. Practice resumes this Friday. More details…"
        val article = AssistSource("Raptors news", "https://www.nba.com/team", detail)
        val item = requireNotNull(AssistFeedRules.story(follow, listOf(article), now)).prepareForDelivery("studio")
        assertTrue(item.deliveryId.isNotBlank())
        assertEquals("studio", item.replyProfile)
        assertEquals(1, Regex("Practice resumes").findAll(item.chatBriefing()).count())
        assertTrue(item.chatBriefing().contains(article.url))
        val restored = Json.decodeFromString<AssistHighlight>(Json.encodeToString(item))
        assertEquals(item, restored.prepareForDelivery("other"))
        assertEquals(item.deliveryId, restored.deliveryKey)
    }

    @Test fun genericFollowsRequireAConfirmedPublicLabelAndSeparateOptIn() {
        val observation = MemoryLearning.observation("Recurring conversation topic: blender")
        val fact = VaultFact("accepted", observation.copy(relation = observation.relation.copy(relationType = "DISCUSSES")), source = "recurring_topic")
        val evidence = MemoryTopicEvidence("blender", "personal", setOf("1:1", "2:2", "3:3"), now)
        val saved = FactVaultSnapshot(enabled = true, facts = listOf(fact), topics = listOf(evidence))
        fun topic(question: String = "What changed in Blender?", memory: FactVaultSnapshot = saved) =
            AssistFeedRules.recurringInterest(question, 3, 3, memory, now)
        assertEquals("blender", topic("What changed in Blender for my studio?"))
        assertNull(topic("Do not follow Blender updates"))
        assertNull(topic("My private Blender project"))
        assertNull(topic("What changed in another application?"))
        assertNull(topic(memory = saved.copy(facts = listOf(fact.copy(localOnly = true)))))
        assertNull(topic(memory = saved.copy(facts = listOf(fact.copy(awaitingReview = true)))))
        assertNull(topic(memory = saved.copy(suppressedChats = setOf(1))))
        assertNull(topic(memory = saved.copy(topics = listOf(evidence.copy(scope = "project:restricted")))))
        val learned = AssistFollow("item", "blender", now, 3, 3, team = false)
        assertFalse(learned.eligible(auto, now))
        val enabled = auto.copy(autoTeams = false, autoTopics = true)
        assertTrue(learned.eligible(enabled, now))
        assertFalse(learned.eligible(enabled, now + 30 * ASSIST_DAY))
        assertFalse(follow.eligible(enabled, now))
    }
}
