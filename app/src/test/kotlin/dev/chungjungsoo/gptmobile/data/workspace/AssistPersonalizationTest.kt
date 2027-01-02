package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSettings
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.MemoryLearning
import dev.chungjungsoo.gptmobile.data.rag.MemoryRecallPolicy
import dev.chungjungsoo.gptmobile.data.rag.VaultFact
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistPersonalizationTest {
    private val policy = AssistPersonalizationPolicy
    private val opted = AssistPreferences(learning = true, learnQuestionStyles = true, suggestRoutines = true, publicChecks = false)
    private val zone = ZoneId.of("America/Toronto")
    private fun monday(week: Long, hour: Int = 8): Long =
        LocalDate.of(2026, 2, 16).plusWeeks(week).atTime(hour, 15).atZone(zone).toInstant().toEpochMilli()

    private fun fact(id: String, text: String, type: String = "QUESTION_STYLE", scope: String = "personal") =
        VaultFact(id, MemoryLearning.observation(text), source = "manual", memoryType = type, scope = scope)

    @Test
    fun learningIsLocalOptInAndRejectsUnsafeSources() {
        val question = "Compare the two GPUs in a table"
        assertNull(policy.observe(question, 1, 1, 1, AssistPreferences()))
        assertNull(policy.observe(question, 1, 1, 1, opted.copy(learning = false)))
        assertNull(policy.observe(question, 1, 0, 1, opted))
        listOf("> $question", "Assistant: $question", "Do not remember this. $question", "Example: $question", "$question using my password", "Never compare in a table").forEach {
            assertNull(it, policy.observe(it, 1, 1, 1, opted))
        }
        val event = requireNotNull(policy.observe(question, 1, 1, 1, opted))
        assertEquals(listOf("COMPARE.TABLE"), event.styles)
        assertFalse(event.toString().contains("GPU"))
    }

    @Test
    fun aRepeatedSourceDoesNotEstablishAStyle() {
        val event = requireNotNull(policy.observe("Compare GPUs in a table", 1, 1, 1, opted))
        val oneChat = listOf(event, event.copy(message = 2), event.copy(message = 3))
        assertTrue(policy.proposals(oneChat, emptySet()).isEmpty())
        val other = event.copy(chat = 2)
        assertTrue(policy.proposals(listOf(event, other, other), emptySet()).isEmpty())
        val sample = oneChat + other
        val choice = policy.proposals(sample, emptySet()).single()
        assertEquals(4, choice.sources.size)
        assertTrue(policy.proposals(sample, setOf(choice.style.key)).isEmpty())
    }

    @Test
    fun confirmedStylesApplyByQuestionAcrossAllEfforts() {
        val personal = fact("personal", AssistStyle(AssistQuestion.COMPARE, AssistFormat.TABLE).text)
        val project = fact("project", AssistStyle(AssistQuestion.COMPARE, AssistFormat.STEPS).text, scope = "project:a")
        val facts = listOf(personal, project)
        IntelligenceEffort.entries.take(6).forEach { level ->
            fun choose(q: String, enabled: Boolean = true) = MemoryRecallPolicy.select(q, facts, FactVaultSettings(useInAssistant = enabled), effort = level)
            assertEquals(listOf(project), choose("Compare two passes"))
            assertTrue(choose("Compare two passes in one sentence").isEmpty())
            assertTrue(choose("Compare two passes without a table").isEmpty())
            assertTrue(choose("Compare two passes", false).isEmpty())
            assertTrue(choose("Why does the Moon have phases?").isEmpty())
        }
        assertTrue(policy.forQuestion("Compare settings", listOf(personal, personal.copy(id = "second")), true).first.isEmpty())
        assertTrue(policy.forQuestion("Compare settings", listOf(personal.copy(awaitingReview = true)), true).first.isEmpty())
    }

    @Test
    fun separateDimensionsComposeAndProjectOverridesJustTheMatchingDimension() {
        val request = "Compare two cameras in a table in English using plain language and metric units"
        val event = requireNotNull(policy.observe(request, 1, 1, 1, opted))
        assertEquals(setOf("COMPARE.TABLE", "COMPARE.ENGLISH", "COMPARE.PLAIN", "COMPARE.METRIC"), event.styles.toSet())
        val personal = listOf(AssistFormat.TABLE, AssistFormat.ENGLISH, AssistFormat.PLAIN, AssistFormat.METRIC).map {
            fact(it.name, AssistStyle(AssistQuestion.COMPARE, it).text)
        }
        val project = fact("project", AssistStyle(AssistQuestion.COMPARE, AssistFormat.IMPERIAL).text, scope = "project:a")
        val facts = personal + project
        assertEquals(personal.dropLast(1) + project, policy.forQuestion("Compare two cameras", facts, true).first)
        assertEquals(listOf(personal[0], personal[1], project), policy.forQuestion("Compare two cameras using technical terminology", facts, true).first)
        assertEquals(personal.dropLast(1), policy.forQuestion("Compare two cameras in metric units", facts, true).first)
        assertEquals(listOf(personal[1], personal[2], project), policy.forQuestion("Compare two cameras without a table", facts, true).first)
        assertEquals(listOf(personal[0], project), policy.forQuestion("Compare two cameras in plain English", facts, true).first)
        assertEquals(listOf(personal[2], project), policy.forQuestion("Compare two cameras in French in one sentence", facts, true).first)
    }

    @Test
    fun directOverridesKeepUnrelatedPreferencesAtEveryEffort() {
        val english = fact("en", AssistStyle(AssistQuestion.COMPARE, AssistFormat.ENGLISH).text)
        val metric = fact("units", AssistStyle(AssistQuestion.COMPARE, AssistFormat.METRIC).text)
        val table = fact("table", AssistStyle(AssistQuestion.COMPARE, AssistFormat.TABLE).text)
        IntelligenceEffort.entries.take(6).forEach { level ->
            fun choose(request: String, vararg facts: VaultFact) =
                MemoryRecallPolicy.select("Compare two cameras $request", facts.toList(), FactVaultSettings(), effort = level)
            assertEquals(listOf(english), choose("in one sentence", table, english))
            assertEquals(listOf(metric), choose("in Portuguese", english, metric))
            assertEquals(listOf(table), choose("using imperial units", metric, table))
            assertEquals(listOf(metric), choose("in English in a table", english, table, metric))
            assertEquals(listOf(metric), choose("and reply in Welsh in a table", english, table, metric))
            listOf("as JSON", "without personalization", "in a table without using my saved preferences", "and translate to French", "using my private notes").forEach {
                assertTrue("$level $it", choose(it, table, english, metric).isEmpty())
            }
        }
    }

    @Test
    fun negationsAndRedactedFragmentsCannotBecomePreferencesOrRoutines() {
        listOf(
            "Compare these without a table",
            "Compare them, not in a table",
            "Compare these in a table off the record",
            "Compare the database table schemas",
            "Compare GPUs in a table. My API key is private123.",
            "My password is example123. Prepare a lesson plan",
            "Skip the weekly plan and prepare a material demo",
            "Compara as câmeras sem tabela",
            "Compare these in a table just this once",
            "Use a table to compare these for this request"
        ).forEach { assertNull(it, policy.observe(it, 1, 1, 1, opted)) }
        val voice = requireNotNull(policy.observe("Compare L. L. M.s in a table, no jargon?", 1, 1, 1, opted))
        assertEquals(setOf("COMPARE.TABLE", "COMPARE.PLAIN"), voice.styles.toSet())
    }

    @Test
    fun delayedQuestionsDoNotEraseRecentInterestOrStealTheNextVisit() {
        val now = monday(4)
        val follow = AssistFollow("local", "Local AI", monday(0), team = false, pinned = true)
        val newer = AssistInterest(now, 2, 22)
        val older = AssistInterest(now - 120_000, 1, 11)
        val recorded = follow.recordInterest(newer, opted).recordInterest(older, opted)
        assertEquals(listOf(older, newer), recorded.interest)
        val feed = AssistFeedState(preferences = opted, follows = listOf(recorded))
        val visited = feed.visit(now + 1, FactVaultSnapshot(enabled = true))
        assertEquals(listOf(older, newer.copy(visited = true)), visited.follows.single().interest)
        assertEquals(recorded, recorded.recordInterest(AssistInterest(now - 31 * ASSIST_DAY, 3, 33), opted))
        assertEquals(recorded, recorded.recordInterest(older, opted))
    }

    @Test
    fun retentionRemovesForgottenAndInvalidVotesBeforeTheyCanCount() {
        val now = monday(4)
        val item = requireNotNull(policy.observe("Prepare a material demo in a table", 1, 1, now, opted))
        val valid = item.copy(message = 2, at = now - ASSIST_DAY)
        val feed = AssistFeedState(
            preferences = opted,
            patterns = listOf(
                item,
                valid,
                item.copy(chat = 0),
                item.copy(chat = 2),
                item.copy(chat = 3),
                item.copy(chat = 4, at = now + 1),
                item.copy(chat = 5, at = now - 2 * ASSIST_DAY),
                item.copy(at = now - 100)
            )
        )
        val facts = FactVaultSnapshot(
            enabled = true,
            settings = FactVaultSettings(retentionDays = 1),
            suppressedChats = setOf(2),
            suppressedMessages = setOf("personal:3:1")
        )
        assertEquals(listOf(valid, item), policy.retained(feed, now, facts))
        assertEquals(listOf(item), policy.retained(feed.copy(clearedAt = valid.at), now, facts))
        assertTrue(policy.retained(feed.copy(preferences = opted.copy(learning = false)), now, facts).isEmpty())
        val tasks = policy.retained(feed, now, facts.copy(settings = facts.settings.copy(learnPreferences = false)))
        assertEquals(listOf(valid, item).map { it.copy(styles = emptyList()) }, tasks)
        assertTrue(tasks.all { it.task.isNotBlank() })
        val styles = policy.retained(feed.copy(preferences = opted.copy(suggestRoutines = false)), now, facts)
        assertTrue(styles.all { it.task.isEmpty() && it.styles.isNotEmpty() })
        assertNull(policy.observe("Prepare a lesson plan and a material demo", 1, 1, now, opted))
    }

    @Test
    fun lateAndReplayedEventsCannotEvictRecentHabitEvidence() {
        val now = monday(4)
        val event = requireNotNull(policy.observe("Prepare a material demo", 1, 1, now, opted))
        val newest = (1..96).map { event.copy(message = it, at = now - 96 + it) }
        val stale = event.copy(message = 97, at = now - ASSIST_DAY)
        val feed = AssistFeedState(preferences = opted, patterns = newest.reversed() + stale + newest.first())
        assertEquals(newest, policy.retained(feed, now))
        val replayed = policy.replacePattern(newest, 1, 1, event.copy(at = monday(5)))
        assertEquals(newest, replayed)
        assertEquals(newest.drop(1), policy.replacePattern(newest, 1, 1, null))
        val tie = feed.copy(patterns = listOf(event, event.copy(message = 2)))
        assertEquals(tie.patterns, policy.retained(tie, now))
    }

    @Test
    fun weeklyEvidenceCountsDistinctDaysAndLocalTimeAcrossDst() {
        val events = listOf(0L, 1L, 3L, 4L).map {
            requireNotNull(policy.observe("Prepare a material demo", 2, it.toInt() + 1, monday(it), opted))
        }
        val now = monday(4, 12)
        val result = policy.habits(events + events, emptySet(), now, zone).single()
        assertEquals(1, result.weekday)
        assertEquals(listOf(495, 495, null, 495, 495), result.weeks)
        assertTrue(policy.habits(events, setOf(result.key), now, zone).isEmpty())
        assertTrue(policy.habits(events.map { it.copy(at = monday(4)) }, emptySet(), now, zone).isEmpty())
        assertTrue(policy.habits(events.drop(1) + events.first().copy(at = monday(0, 17)), emptySet(), now, zone).isEmpty())
    }

    @Test
    fun aRemovedOrArchivedRoutineCannotRun() {
        val item = fact("routine", "Prepare a lesson on Mondays", "ROUTINE").copy(localOnly = true)
        val snapshot = FactVaultSnapshot(enabled = true, facts = listOf(item))
        assertTrue(snapshot.assistRoutineActive(item.id, 30))
        listOf(item.copy(enabled = false), item.copy(validUntilMillis = 30), item.copy(localOnly = false), item.copy(scope = "project:a")).forEach {
            assertFalse(snapshot.copy(facts = listOf(it)).assistRoutineActive(item.id, 30))
        }
        assertFalse(snapshot.copy(facts = emptyList()).assistRoutineActive(item.id, 30))
        assertFalse(snapshot.copy(settings = FactVaultSettings(useInAssistant = false)).assistRoutineActive(item.id, 30))
    }

    @Test
    fun projectSelectionIsRequiredAndCannotPullFromOtherProjects() {
        val last = fact("yes", "Use an unlit pass", "DECISION", "project:a")
        val items = listOf(last, last.copy(id = "b", scope = "project:b"), last.copy(id = "p", scope = "personal"), last.copy(id = "hidden", awaitingReview = true))
        val snapshot = FactVaultSnapshot(enabled = true, facts = items)
        assertEquals(listOf(last), policy.projectFacts(snapshot, "a", 20))
        assertTrue(policy.projectFacts(snapshot, null, 20).isEmpty())
        assertTrue(policy.projectFacts(snapshot.copy(enabled = false), "a", 20).isEmpty())
    }

    @Test
    fun feedbackDoesNotGrantSearchAndIsBoundToTheDelivery() {
        val follow = AssistFollow("local", "Local AI", 10, team = false)
        val item = AssistHighlight("a", "topic", "Update", "Detail", "Site", "https://example.com", 30, 80, "Approved", follow.id, deliveryId = "delivery")
        val state = AssistFeedState(preferences = opted, follows = listOf(follow), highlights = listOf(item))
        val boosted = state.tuneStory(item, AssistFeedback.MORE, 40)
        assertTrue(boosted.follows.single().boosted)
        assertFalse(boosted.hasWork(41))
        assertEquals(follow.started, boosted.follows.single().started)
        assertTrue(state.tuneStory(item, AssistFeedback.KNOWN, 40).dismissed.contains(item.id))
        assertFalse(state.tuneStory(item, AssistFeedback.SNOOZE, 40).follows.single().eligible(opted, 100))
        assertEquals(state, state.tuneStory(item.copy(deliveryId = "old"), AssistFeedback.STOP, 40))
        val stopped = state.tuneStory(item, AssistFeedback.STOP, 40)
        assertTrue(stopped.follows.isEmpty() && stopped.highlights.isEmpty() && follow.name in stopped.muted)
    }

    @Test
    fun legacyFeedsNeverOptIntoLearningOrExternalMemory() {
        val old = Json.decodeFromString<AssistFeedState>("""{"preferences":{"learning":true,"profile":"p"}}""")
        assertTrue(old.patterns.isEmpty())
        val p = old.preferences
        assertFalse(p.cloudMemory || p.gatewayMemory || p.learnQuestionStyles || p.suggestRoutines || p.projectContinuity)
        assertEquals("p", p.profile)
    }
}
