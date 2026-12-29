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

    @Test fun transientFailuresRetryQuicklyAndRespectTheSourceCooldown() {
        for (attempt in 0..1) {
            assertEquals(AssistPublicChecks.Retry(now, true), AssistPublicChecks.afterFailure(false, now, attempt, 0))
        }
        assertEquals(AssistPublicChecks.Retry(now + ASSIST_DAY, false), AssistPublicChecks.afterFailure(false, now, 2, 0))
        assertEquals(AssistPublicChecks.Retry(now + AssistPublicChecks.TEAM_INTERVAL, false), AssistPublicChecks.afterFailure(true, now, 0, null))
        val cooldown = now + 2 * ASSIST_DAY
        assertEquals(AssistPublicChecks.Retry(cooldown, false), AssistPublicChecks.afterFailure(false, now, 0, cooldown))
    }

    @Test fun restoringTheFeedKicksOnlyDueChecks() {
        assertTrue(state.hasDueCheck(now))
        assertFalse(state.copy(preferences = auto.copy(publicChecks = false)).hasDueCheck(now))
        for (waiting in listOf(follow.copy(lastCheck = now), follow.copy(paused = true), follow.copy(retryAt = now + 1), follow.copy(snoozedUntil = now + 1))) {
            assertFalse(state.copy(follows = listOf(waiting)).hasDueCheck(now))
        }
        assertTrue(state.copy(follows = emptyList(), preferences = auto.copy(nearby = true, area = "Toronto")).hasDueCheck(now))
    }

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

    @Test fun rankingCreditsDistinctQuestionsOneVisitAndOneOpenWithoutExtendingTheFollow() {
        val facts = FactVaultSnapshot(enabled = true)
        val first = follow.recordInterest(AssistInterest(now, 23, 12), auto)
        val repeated = first.recordInterest(AssistInterest(now + 1, 23, 13), auto)
        assertEquals(repeated, repeated.recordInterest(AssistInterest(now + 2, 23, 13), auto))
        assertTrue(repeated.priority(now + 2) > first.priority(now + 2))
        val feed = state.copy(follows = listOf(repeated))
        val visited = feed.visit(now + 3, facts)
        assertTrue(visited.follows.single().priority(now + 3) > repeated.priority(now + 3))
        assertEquals(visited, visited.visit(now + 4, facts))
        assertEquals(feed, feed.visit(now + 4_000_000L, facts))
        assertEquals(feed, feed.visit(now + 4, facts.copy(enabled = false)))
        val item = requireNotNull(AssistFeedRules.games(follow, listOf(event(1)), null, now).second).prepareForDelivery("profile")
        val opened = visited.copy(highlights = listOf(item)).openHighlight(item, now + 5, facts)
        val restored = Json.decodeFromString<AssistFeedState>(Json.encodeToString(opened))
        assertEquals(opened, restored.openHighlight(item, now + 6, facts))
        val ranked = restored.follows.single()
        assertTrue(ranked.priority(now + 6) > visited.follows.single().priority(now + 6))
        assertTrue(ranked.priority(now + 15 * ASSIST_DAY) < ranked.priority(now + 6))
        assertEquals(0, ranked.priority(now + 30 * ASSIST_DAY))
        assertEquals(follow, ranked.copy(interest = emptyList()))
        assertTrue(restored.withPreferences(auto.copy(learning = false)).follows.single().interest.isEmpty())
        val forgotten = facts.copy(suppressedMessages = setOf("personal:23:13"))
        assertEquals(first, visited.visible(now + 6, forgotten).follows.single())
        assertTrue(visited.visible(now + 6, facts.copy(enabled = false)).follows.single().interest.isEmpty())
    }

    @Test fun editedSearchRemovesOnlyItsOwnVoteAndPreservesPinnedChoices() {
        val initial = follow.recordInterest(AssistInterest(now - 10, 23, 12), auto)
        val again = initial.recordInterest(AssistInterest(now - 5, 23, 13), auto)
        val item = AssistHighlight("story", "news", "Title", "Text", "Source", "", now, now + 1000, "Reason", followId = follow.id)
        val saved = state.copy(follows = listOf(again), highlights = listOf(item))
        assertEquals(saved, saved.correctedInterest(23, 13, team.id, null))
        assertEquals(initial, saved.correctedInterest(23, 13, null, null).follows.single())
        val changed = saved.correctedInterest(23, 12, null, "blender")
        assertTrue(changed.follows.isEmpty() && changed.highlights.isEmpty())
        val pinned = saved.copy(follows = listOf(again.copy(pinned = true))).correctedInterest(23, 12, null, "blender")
        assertEquals(13, pinned.follows.single().interest.single().message)
        assertEquals(listOf(item), pinned.highlights)
    }

    @Test fun visitsCannotReinforceTopicsAfterMemoryPermissionOrApprovalIsWithdrawn() {
        val observation = MemoryLearning.observation("Recurring conversation topic: blender")
        val fact = VaultFact("accepted", observation.copy(relation = observation.relation.copy(relationType = "DISCUSSES")), source = "recurring_topic")
        val evidence = MemoryTopicEvidence("blender", "personal", setOf("1:1", "2:2", "3:3"), now)
        val memory = FactVaultSnapshot(enabled = true, facts = listOf(fact), topics = listOf(evidence))
        val preferences = auto.copy(autoTopics = true)
        val topic = AssistFollow("b", "blender", now - 20, 3, 3, team = false).recordInterest(AssistInterest(now, 3, 3), preferences)
        val feed = state.copy(preferences = preferences, follows = listOf(topic))
        assertTrue(feed.visit(now, memory).follows.single().interest.single().visited)
        assertEquals(feed, feed.visit(now, memory.copy(settings = memory.settings.copy(learnInterests = false))))
        assertEquals(feed, feed.visit(now, memory.copy(facts = listOf(fact.copy(awaitingReview = true)))))
        assertEquals(feed, feed.visit(now, memory.copy(suppressedMessages = setOf("personal:2:2"))))
    }

    @Test fun visitsOnlyCountForTheMostRecentlyDiscussedActiveFollow() {
        val first = follow.recordInterest(AssistInterest(now - 10, 23, 12), auto)
        val other = follow.copy(id = "other", sourceChat = 44).recordInterest(AssistInterest(now - 5, 44, 12), auto)
        val many = (1..40).fold(first) { updated, i -> updated.recordInterest(AssistInterest(now + i, 25, i), auto) }
        assertEquals(8, many.interest.size)
        val both = state.copy(follows = listOf(first, other))
        val facts = FactVaultSnapshot(enabled = true)
        val ranked = both.visit(now, facts).visible(now, facts).follows
        assertEquals("other", ranked.first().id)
        assertEquals(first, ranked.last())
        val paused = first.copy(paused = true)
        assertEquals(paused, paused.recordInterest(AssistInterest(now, 55, 1), auto))
        val done = first.copy(limit = 1, finals = listOf("final"))
        assertEquals(done, done.recordInterest(AssistInterest(now, 55, 1), auto))
    }

    @Test fun approvedVoiceTopicsPreserveFrequencyReviewEligibilityAndSourceRevocation() {
        fun evidence(label: String, count: Int, last: Long) =
            MemoryTopicEvidence(label, "personal", (1..count).map { "$it:$it" }.toSet(), last)
        val topics = listOf(evidence("blender", 3, now), evidence("large language models", 6, now - 5))
        val facts = topics.map { interest ->
            val observation = MemoryLearning.observation("Recurring conversation topic: ${interest.label}")
            VaultFact(interest.label, observation.copy(relation = observation.relation.copy(relationType = "DISCUSSES")), source = "recurring_topic")
        }
        val memory = FactVaultSnapshot(enabled = true, facts = facts, topics = topics)
        val label = "large language models"
        val question = "How do L. L. M.s work?"
        assertEquals(label, AssistFeedRules.recurringInterest(question, 6, 6, memory, now))
        assertNull(AssistFeedRules.recurringInterest("Remind me to check LLMs", 6, 6, memory, now))
        assertNull(AssistFeedRules.recurringInterest(question, 6, 6, memory.copy(suppressedMessages = setOf("personal:6:6")), now))
        assertEquals(listOf(label, "blender"), state.suggestedTopics(memory, now))
        assertEquals(listOf("blender"), state.copy(muted = listOf(label.uppercase())).suggestedTopics(memory, now))
        assertEquals(listOf("blender"), state.suggestedTopics(memory.copy(facts = listOf(facts.first(), facts.last().copy(awaitingReview = true))), now))
        assertEquals(listOf("blender", label), state.suggestedTopics(memory.copy(settings = memory.settings.copy(rankByFrequency = false)), now))
        assertTrue(state.copy(clearedAt = now).suggestedTopics(memory, now).isEmpty())
        val rotated = memory.copy(facts = listOf(facts.last().copy(sourceChatId = 71, sourceMessageId = 42)))
        assertEquals(label, AssistFeedRules.recurringInterest(question, 71, 42, rotated, now))
        assertNull(AssistFeedRules.recurringInterest(question, 71, 42, rotated.copy(suppressedChats = setOf(71)), now))
    }

    @Test fun disabledLearningAndForgottenChatsCannotResurfaceOldSignals() {
        val preferences = auto.copy(suggestRoutines = true, learnQuestionStyles = true)
        val pattern = requireNotNull(AssistPersonalizationPolicy.observe("Prepare a material demo", 7, 99, now, preferences))
        val old = AssistInterest(now - 2 * ASSIST_DAY, 2, 3)
        val active = AssistInterest(now, 7, 99)
        val manual = AssistFollow("manual", "Topic", now - 3 * ASSIST_DAY, interest = listOf(old, active))
        val feed = state.copy(preferences = preferences, follows = listOf(manual), patterns = listOf(pattern))
        val facts = FactVaultSnapshot(enabled = true, suppressedChats = setOf(7))
        val clean = feed.withoutForgottenSources(facts, now)
        assertTrue(clean.patterns.isEmpty())
        assertEquals(listOf(old), clean.follows.single().interest)
        val shorter = facts.copy(settings = facts.settings.copy(retentionDays = 1))
        assertTrue(feed.visible(now, shorter).follows.single().interest.isEmpty())
        val disabled = feed.withPreferences(preferences.copy(learning = false)).preferences
        assertFalse(disabled.suggestRoutines || disabled.learnQuestionStyles)
    }

    @Test fun invalidOrRedactedSourcesCannotStartARecurringFollow() {
        val observation = MemoryLearning.observation("Recurring conversation topic: blender")
        val fact = VaultFact("accepted", observation.copy(relation = observation.relation.copy(relationType = "DISCUSSES")), source = "recurring_topic")
        val evidence = MemoryTopicEvidence("blender", "personal", setOf("1:1", "2:2", "3:3"), now)
        val saved = FactVaultSnapshot(enabled = true, facts = listOf(fact), topics = listOf(evidence))
        for (key in listOf("0:2", "2:0", "2:02", "2", "1:1:1")) {
            assertTrue(saved.copy(topics = listOf(evidence.copy(messageKeys = setOf("1:1", "2:2", key)))).personalInterests(now).isEmpty())
        }
        val forgotten = saved.copy(facts = listOf(fact.copy(evidenceSources = setOf("7:8"))), suppressedChats = setOf(7))
        assertTrue(forgotten.personalInterests(now, source = "7:8").isEmpty())
        for (prefix in listOf("My password is hidden. ", "Off the record, ", "This time only, ")) {
            assertNull(AssistFeedRules.recurringInterest(prefix + "What changed in Blender?", 3, 3, saved, now))
            assertNull(AssistFeedRules.candidate(prefix + "What is the Raptors score?"))
        }
    }

    @Test fun extendedLabelsAreRecognizedOnlyAfterUpdatedApproval() {
        val legacy = Json.decodeFromString<AssistPreferences>("""{"learning":true,"autoTopics":true}""")
        assertTrue(legacy.voiceGreeting)
        assertFalse(legacy.expandedTopics)
        val updated = legacy.copy(expandedTopics = true)
        val examples = mapOf(
            "game development" to "What is new in game dev?",
            "3d modelling" to "Tell me about three D modeling?",
            "android development" to "How do I learn Android app development?",
            "space exploration" to "Tell me the latest space exploration news",
            "electric vehicles" to "Which electric vehicle has the best range?"
        )
        assertEquals(examples.keys, (AssistFeedRules.publicTopics - AssistFeedRules.allowedTopics(false).toSet()).toSet())
        for ((label, spoken) in examples) {
            val observation = MemoryLearning.observation("Recurring conversation topic: $label")
            val fact = VaultFact(label, observation.copy(relation = observation.relation.copy(relationType = "DISCUSSES")), source = "recurring_topic")
            val evidence = MemoryTopicEvidence(label, "personal", setOf("1:1", "2:2", "3:3"), now)
            val facts = FactVaultSnapshot(enabled = true, facts = listOf(fact), topics = listOf(evidence))
            val automatic = AssistFollow(label, label, now, 3, 3, team = false)
            assertFalse(automatic.eligible(legacy, now))
            assertTrue(automatic.eligible(updated, now))
            assertNull(AssistFeedRules.recurringInterest(spoken, 3, 3, facts, now, legacy.expandedTopics))
            assertEquals(label, AssistFeedRules.recurringInterest(spoken, 3, 3, facts, now, updated.expandedTopics))
        }
    }
}
