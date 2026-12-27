package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.knowledge.MemoryScope
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeState
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.rag.FactVaultRepository
import dev.chungjungsoo.gptmobile.data.rag.FactVaultSnapshot
import dev.chungjungsoo.gptmobile.data.rag.RecurringTopicLearning
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedStore
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistInterest
import dev.chungjungsoo.gptmobile.data.workspace.AssistOptions
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistSports
import dev.chungjungsoo.gptmobile.data.workspace.AssistStore
import dev.chungjungsoo.gptmobile.data.workspace.VoiceReminders
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAssistantTest {
    @Test fun localTimeHolidaysAndPersonalizationRespectVoiceAndCalendarSwitches() {
        val p = AssistPreferences(name = "Melo", holidays = true)
        val now = LocalDateTime.of(2027, 1, 1, 10, 15)
        assertEquals("Happy New Year, Melo", voiceGreeting(p, now))
        assertEquals("Good morning, Melo", voiceGreeting(p.copy(mutedDates = listOf("01-01")), now))
        assertEquals("Good evening, Melo", voiceGreeting(p.copy(holidays = false), now.withHour(21)))
        assertEquals("Good afternoon", voiceGreeting(AssistPreferences(), now.withHour(15)))
        assertEquals("Merry Christmas, Melo", voiceGreeting(p, now.minusDays(7)))
        assertNull(voiceGreeting(p.copy(voiceGreeting = false), now))
        assertNull(voiceGreeting(p.copy(greeting = false), now))
    }

    @Test fun openingGreetingRequiresTheSameLivePreferencesAndPrivacyPolicy() = runBlocking {
        val store = mockk<AssistStore>()
        val feed = mockk<AssistFeedStore>()
        val privacy = mockk<PrivacyModeStore>()
        val options = MutableStateFlow(AssistOptions(enabled = true))
        val protection = MutableStateFlow(PrivacyModeState(revision = 2L))
        every { store.options } returns options
        every { privacy.state } returns protection
        every { privacy.snapshot() } answers { protection.value }
        coEvery { feed.read() } returns (7L to AssistFeedState(preferences = AssistPreferences(name = "Melo")))
        coEvery { feed.current(7L, 2L) } returns true
        val assistant = VoiceAssistant(store, feed, privacy, mockk(), mockk())
        assertTrue(assistant.greeting()?.endsWith(", Melo") == true)
        coEvery { feed.current(7L, 2L) } returns false
        assertNull(assistant.greeting())
        coEvery { feed.current(7L, 2L) } coAnswers {
            protection.value = PrivacyModeState(enabled = true, revision = 3L)
            true
        }
        assertNull(assistant.greeting())
        assertNull(assistant.greeting())
        protection.value = PrivacyModeState(revision = 4L)
        options.value = AssistOptions(enabled = false)
        assertNull(assistant.greeting())
        coVerify(exactly = 3) { feed.read() }
    }

    @Test fun directCommandsAreNotGeneralMemoryRequests() {
        assertEquals(VoiceAssistantCommand.REMINDER, VoiceAssistantCommand.detect("Remind me in 30 mins to turn off the oven."))
        assertEquals(VoiceAssistantCommand.FOLLOWING, VoiceAssistantCommand.detect("What am I following?"))
        assertNull(VoiceAssistantCommand.detect("Remind me what I said about the oven"))
        assertNull(VoiceAssistantCommand.detect("Translate ‘remind me in 30 minutes to turn off the oven’"))
        assertNull(VoiceAssistantCommand.detect("What am I following up on tomorrow?"))
    }

    @Test fun aSuggestedReminderIsBoundToThisChatAndOneExplicitConfirmation() = runBlocking {
        val tasks = mockk<AssistStore>()
        val privacy = mockk<PrivacyModeStore>()
        val protection = MutableStateFlow(PrivacyModeState())
        every { tasks.options } returns MutableStateFlow(AssistOptions(enabled = true))
        every { privacy.state } returns protection
        every { privacy.snapshot() } answers { protection.value }
        val reminders = mockk<VoiceReminders>()
        coEvery { reminders.confirmHome("open the material file", any(), "voice", any()) } returns "Saved on Home"
        val assistant = VoiceAssistant(tasks, mockk(), privacy, mockk(), reminders)
        suspend fun speak(text: String, chat: Int = 4) =
            assistant.respond(requireNotNull(assistant.commandFor(text)), text, "voice", chat, { false }, { true })
        val phrase = "Remind me to open the material file before class."
        assertTrue(speak(phrase).contains("8:45 AM"))
        assertNull(VoiceAssistantCommand.detect("Yes"))
        assertFalse(speak("Confirm reminder", 5).contains("Saved"))
        speak(phrase)
        speak("Cancel reminder")
        assertFalse(speak("Confirm reminder").contains("Saved"))
        speak(phrase)
        assertEquals(VoiceAssistantCommand.CANCEL_REMINDER, assistant.commandFor("Never mind."))
        speak("Never mind.")
        assertNull(assistant.commandFor("Never mind."))
        assertFalse(speak("Confirm reminder").contains("Saved"))
        speak(phrase)
        assistant.discardProposal()
        assertFalse(speak("Confirm reminder").contains("Saved"))
        speak(phrase)
        protection.value = PrivacyModeState(revision = 2L)
        assertFalse(speak("Confirm reminder").contains("Saved"))
        coVerify(exactly = 0) { reminders.confirmHome(any(), any(), any(), any()) }
        speak(phrase)
        assertEquals("Saved on Home", speak("Confirm reminder."))
        assertFalse(speak("Confirm reminder").contains("Saved"))
        coVerify(exactly = 1) { reminders.confirmHome(any(), any(), any(), any()) }
    }

    @Test fun dictatedAndTypedSearchesCountUniqueAcceptedSources() {
        val samples = listOf("How are L.L.M.s trained?", "Latest news on L L M", "What are large language models?")
        var topics = samples.foldIndexed(emptyList<dev.chungjungsoo.gptmobile.data.rag.MemoryTopicEvidence>()) { index, prior, query ->
            RecurringTopicLearning.observe(prior, query, 1, index + 1, "personal", 100L + index)
        }
        topics = RecurringTopicLearning.observe(topics, samples.last(), 1, 3, "personal", 103L)
        assertEquals(setOf("1:1", "1:2", "1:3"), topics.single { it.label == "large language models" }.messageKeys)
        assertTrue("artificial intelligence" in RecurringTopicLearning.topics("A.I. news"))
        assertTrue("artificial intelligence" in RecurringTopicLearning.topics("What's new with A I?"))
        assertFalse("artificial intelligence" in RecurringTopicLearning.topics("a nice day in Canada"))
        assertTrue("3d modelling" in RecurringTopicLearning.topics("How do I start three D modeling?"))
        assertTrue("unreal engine" in RecurringTopicLearning.topics("How do I install UE5?"))
    }

    @Test fun removingAVoiceQuestionRetractsOnlyTheMatchingScope() {
        val personal = RecurringTopicLearning.observe(emptyList(), "Machine learning?", 7, 5, "personal", 100L)
        val both = RecurringTopicLearning.observe(personal, "Machine learning?", 7, 5, "project:one", 101L)
        val result = RecurringTopicLearning.observe(both, "", 7, 5, "personal", 102L)
        assertTrue(result.none { it.scope == "personal" })
        assertTrue(result.any { it.scope == "project:one" && it.label == "machine learning" })
    }

    @Test fun spokenFollowsUseOnlyCurrentApprovedPublicLabelsAndRecheckPrivacy() = runBlocking {
        val tasks = mockk<AssistStore>()
        val feed = mockk<AssistFeedStore>()
        val privacy = mockk<PrivacyModeStore>()
        val memory = mockk<FactVaultRepository>()
        val options = MutableStateFlow(AssistOptions(enabled = true))
        val protection = MutableStateFlow(PrivacyModeState())
        every { tasks.options } returns options
        every { privacy.state } returns protection
        every { privacy.snapshot() } answers { protection.value }
        val facts = MutableStateFlow(FactVaultSnapshot(enabled = true))
        every { memory.state } returns facts
        coEvery { memory.ensureLoadedReadOnly() } returns Unit
        coEvery { memory.scopeForChat(4) } returns MemoryScope()
        val now = System.currentTimeMillis()
        val p = AssistPreferences(learning = true, autoTopics = true)
        val topic = AssistFollow("one", "blender", now, team = false, pinned = true)
        val subscribed = listOf(
            topic,
            topic.copy(id = "two", name = "private note"),
            topic.copy(id = "three", name = "machine learning", interest = listOf(AssistInterest(now))),
            topic.copy(id = "four", name = "astrophotography", paused = true)
        )
        coEvery { feed.read() } returns (7L to AssistFeedState(preferences = p, follows = subscribed))
        coEvery { feed.validSource(any(), memory) } returns true
        coEvery { feed.current(7L, 0L) } returns true
        val assistant = VoiceAssistant(tasks, feed, privacy, memory, mockk())
        suspend fun ask(canRecall: Boolean = true, question: String = "What am I following?") =
            assistant.respond(requireNotNull(VoiceAssistantCommand.detect(question)), question, "voice", 4, { canRecall }, { true })
        assertEquals("Your top public follows include machine learning, blender.", ask())
        val team = requireNotNull(AssistSports.byName("Toronto Raptors"))
        val all = subscribed + listOf(
            AssistFollow(team.id, team.name, now, team = true),
            topic.copy(id = "five", name = "game development", boosted = true),
            topic.copy(id = "six", name = "unreal engine", boosted = true, snoozedUntil = now + 60_000L)
        )
        coEvery { feed.read() } returns (7L to AssistFeedState(preferences = p, follows = all, preferredInterest = "Blender"))
        assertEquals("Your top public topics include blender, game development, machine learning.", ask(question = "What topics am I following?"))
        assertEquals("Your top public teams include Toronto Raptors.", ask(question = "Read my followed teams."))
        assertFalse(ask(false).contains("blender"))
        coEvery { feed.current(7L, 0L) } returns false
        assertFalse(ask().contains("blender"))
        protection.value = PrivacyModeState(enabled = true)
        assertNull(assistant.greeting())
        assertFalse(ask().contains("blender"))
        coVerify(exactly = 4) { feed.read() }
    }
}
