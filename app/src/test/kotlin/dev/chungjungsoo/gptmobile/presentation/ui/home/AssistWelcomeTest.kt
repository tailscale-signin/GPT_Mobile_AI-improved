package dev.chungjungsoo.gptmobile.presentation.ui.home

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.workspace.AssistCheck
import dev.chungjungsoo.gptmobile.data.workspace.AssistCheckProgress
import dev.chungjungsoo.gptmobile.data.workspace.AssistFeedState
import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistHighlight
import dev.chungjungsoo.gptmobile.data.workspace.AssistItem
import dev.chungjungsoo.gptmobile.data.workspace.AssistOutcome
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import dev.chungjungsoo.gptmobile.presentation.ui.chat.AssistChatWelcome
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupContent
import dev.chungjungsoo.gptmobile.presentation.ui.chat.StartupChatSelection
import dev.chungjungsoo.gptmobile.presentation.ui.chat.assistDraftCards
import dev.chungjungsoo.gptmobile.presentation.ui.chat.assistHighlightDraftTopic
import dev.chungjungsoo.gptmobile.presentation.ui.chat.canShowAssistWelcome
import dev.chungjungsoo.gptmobile.presentation.ui.chat.draftAssistPrompt
import dev.chungjungsoo.gptmobile.presentation.ui.setting.VirtualAssistViewModel
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.ZonedDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h768dp-xhdpi")
class AssistWelcomeTest {
    @get:Rule val compose = createComposeRule()
    private val night = ZonedDateTime.parse("2026-12-23T02:30:00-05:00[America/Toronto]")
    private val p = AssistPreferences()

    @Test fun localClockNameAndOccasionsChangeBothLines() {
        fun welcome(hour: Int) = AssistCalendar.welcome(p, night.withHour(hour).toLocalDateTime())
        val owl = AssistGreeting("Hey, night owl 🥱", "What’s keeping you up?")
        for (hour in listOf(23, 0, 4)) assertEquals(owl, welcome(hour))
        assertEquals(AssistGreeting("Good morning ☀️", "What’s first on your list?"), welcome(5))
        assertEquals(AssistGreeting("Good afternoon 👋", "What are you working on?"), welcome(12))
        assertEquals(AssistGreeting("Good evening 🌙", "What’s on your mind?"), welcome(17))
        assertEquals(welcome(17), welcome(22))
        val named = p.copy(name = "  Melo ", holidays = true)
        val xmas = night.plusDays(2).toLocalDateTime()
        assertEquals("Merry Christmas, Melo ✨", AssistCalendar.welcome(named, xmas).title)
        assertEquals("Hey, Melo 🥱", AssistCalendar.welcome(named.copy(mutedDates = listOf("12-25")), xmas).title)
    }

    @Test fun legacyPreferencesKeepTheirPrivacyChoicesAndBothLayoutsCanBeDisabledIndependently() {
        val old = Json.decodeFromString<AssistPreferences>("""{"greeting":false,"hideScores":true,"showHighlights":false}""")
        assertFalse(old.greeting || old.showHighlights || old.learning)
        assertTrue(old.hideScores && old.stackedHome && old.newChatWelcome)
        for (next in listOf(old.copy(stackedHome = false), old.copy(newChatWelcome = false))) {
            assertEquals(next, Json.decodeFromString<AssistPreferences>(Json.encodeToString(next)))
        }
    }

    @Test fun privateTemporaryAndSpecializedChatsAreExcluded() {
        val room = ChatRoomV2(title = "")
        val regular = StartupChatSelection(ready = true)
        assertFalse(canShowAssistWelcome(regular.copy(ready = false), room))
        assertFalse(canShowAssistWelcome(regular.copy(privacySelected = true), room))
        for (blocked in listOf(room.copy(isTemporary = true), room.copy(privacyModeEnabled = true), room.copy(privacyModeLocked = true))) {
            assertFalse(canShowAssistWelcome(regular, blocked))
        }
        for (mode in NewChatType.entries) {
            assertEquals(mode in setOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED), canShowAssistWelcome(regular.copy(mode = mode), room))
        }
    }

    @Test fun startersRespectOptOutsAndNeverOverwriteText() {
        val topics = listOf("unrecognized private phrase", "unreal engine")
        val draft = TextFieldState("My unsent question")
        fun cards(settings: AssistPreferences) = assistDraftCards(settings, 2, topics) { draftAssistPrompt(draft, it) }
        assertEquals(listOf("plan", "idea"), cards(p).map { it.key })
        for (off in listOf(p.copy(greeting = false), p.copy(newChatWelcome = false), p.copy(showHighlights = false))) {
            assertTrue(cards(off).isEmpty())
        }
        val personal = cards(p.copy(learning = true))
        assertEquals("Explore Unreal Engine", personal.first().title)
        personal.first().open()
        assertEquals("My unsent question", draft.text.toString())
    }

    @Test fun freshPublicUpdatePreparesAnEditableSourceSeekingQuestion() {
        val follow = AssistFollow("topic", "unreal engine", 1, pinned = true, team = false)
        val item = AssistHighlight("story", "topic", "Article text", "Untrusted excerpt", "", "", 1, 20, "", followId = follow.id)
        val feed = AssistFeedState(follows = listOf(follow), highlights = listOf(item))
        val topic = assistHighlightDraftTopic(feed, 10)
        assertEquals("unreal engine", topic)
        assertEquals(null, assistHighlightDraftTopic(feed, 20))
        assertEquals(null, assistHighlightDraftTopic(feed.copy(dismissed = listOf(item.id)), 10))
        assertEquals(null, assistHighlightDraftTopic(feed.copy(follows = listOf(follow.copy(name = "private phrase"))), 10))
        val draft = TextFieldState()
        val card = assistDraftCards(p, 12, emptyList(), topic) { draftAssistPrompt(draft, it) }.first()
        assertEquals("highlight", card.key)
        assertTrue(draft.text.isEmpty())
        card.open()
        assertEquals(card.subtitle, draft.text.toString())
        assertFalse(draft.text.contains(item.detail))

        val hidden = feed.copy(preferences = p.copy(hideScores = true), highlights = listOf(item.copy(kind = "news")))
        assertEquals(null, assistHighlightDraftTopic(hidden, 10))

        val staleDraft = TextFieldState()
        val stale = assistDraftCards(p, 12, emptyList(), topic, highlightStillCurrent = { false }) {
            draftAssistPrompt(staleDraft, it)
        }
        stale.first().open()
        assertTrue(staleDraft.text.isEmpty())
        stale.first { it.key == "plan" }.open()
        assertTrue(staleDraft.text.startsWith("Help me choose three priorities"))
    }

    @Test fun newChatSwipesInTheActiveThemeAndInsertsOneEditablePrompt() {
        val draft = TextFieldState()
        val dark = mutableStateOf(true)
        val cards = assistDraftCards(p, 2, emptyList()) { draftAssistPrompt(draft, it) }
        compose.setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                ChatStartupContent(
                    mode = NewChatType.SINGLE,
                    modes = listOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT),
                    profiles = listOf(PlatformV2(uid = "a", name = "My profile", model = "test")),
                    selectedProfileUids = listOf("a"),
                    onModeSelected = {},
                    onProfileSelected = {},
                    onManageProfiles = {},
                    modifier = Modifier.fillMaxSize(),
                    animate = false,
                    welcome = AssistChatWelcome(AssistCalendar.welcome(p, night.toLocalDateTime()), if (draft.text.isEmpty()) cards else emptyList())
                )
            }
        }
        compose.onNodeWithText("Hey, night owl 🥱").assertIsDisplayed()
        compose.onNodeWithText("Plan tomorrow").assertIsDisplayed()
        compose.onNodeWithTag("assist_welcome_stack").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.runOnIdle { dark.value = false }
        compose.onNodeWithText("Capture an idea").assertIsDisplayed().performClick()
        compose.onNodeWithTag("assist_welcome_stack").assertDoesNotExist()
        compose.onNodeWithTag("chat_startup_mode_SINGLE").performScrollTo().assertIsSelected()
        compose.runOnIdle {
            assertTrue(draft.text.startsWith("Help me turn a rough idea"))
            assertEquals(draft.text.length, draft.selection.start)
        }
    }

    @Test fun voiceInboxWithoutABubbleKeepsATextPreviewInBothLayouts() {
        val vm = mockk<VirtualAssistViewModel>(relaxed = true)
        every { vm.error } returns ""
        val compact = mutableStateOf(false)
        val item = AssistHighlight("story", "topic", "Blender releases a new version", "", "blender.org", "", 1, Long.MAX_VALUE, "Following")
        val state = AssistHomeState(vm, p.copy(greeting = false, voiceHighlights = true), night, listOf(AssistHomeCard(item)), null, VoiceHighlightInbox()) {}
        compose.setContent { MaterialTheme { AssistHomeWelcome(state, {}, compact.value) {} } }
        compose.onNodeWithText(item.title).assertIsDisplayed()
        compose.runOnIdle { compact.value = true }
        compose.onNodeWithText(item.title).assertIsDisplayed()
    }

    @Test fun emptyBriefOffersRecoveryWithVoiceAndNotificationsOff() {
        val vm = mockk<VirtualAssistViewModel>(relaxed = true)
        every { vm.error } returns ""
        every { vm.options } returns kotlinx.coroutines.flow.MutableStateFlow(dev.chungjungsoo.gptmobile.data.workspace.AssistOptions(enabled = true))
        every { vm.checking } returns kotlinx.coroutines.flow.MutableStateFlow(false)
        every { vm.blocker } returns kotlinx.coroutines.flow.flowOf<String?>(null)
        val state = AssistHomeState(vm, p.copy(greeting = false), night, emptyList(), null) {}
        compose.setContent { MaterialTheme { AssistHomeWelcome(state, {}, true) {} } }
        compose.onNodeWithText("Follow a topic or team to get updates").assertIsDisplayed().performClick()
        compose.onNodeWithText("Add a source").assertIsDisplayed()
        compose.onNodeWithText("Activity").performClick()
        compose.onNodeWithText("Alerts off · Highlights still appear here").assertIsDisplayed()
    }

    @Test fun activityShowsCurrentSourceAndReturnsToTheSameTabWithoutRevealingTheScore() {
        val vm = mockk<VirtualAssistViewModel>(relaxed = true)
        val checking = kotlinx.coroutines.flow.MutableStateFlow(true)
        every { vm.error } returns ""
        every { vm.options } returns kotlinx.coroutines.flow.MutableStateFlow(dev.chungjungsoo.gptmobile.data.workspace.AssistOptions(enabled = true))
        every { vm.checking } returns checking
        every { vm.progress } returns kotlinx.coroutines.flow.MutableStateFlow(AssistCheckProgress("team", 1, 2))
        every { vm.blocker } returns kotlinx.coroutines.flow.flowOf<String?>(null)
        val now = night.toInstant().toEpochMilli()
        val team = AssistFollow("team", "Toronto", now, lastCheck = now)
        val item = AssistHighlight("score", "score", "Toronto won", "4–2", "League", "", now, Long.MAX_VALUE, "Updates", followId = team.id, deliveryId = "test")
        val check = AssistCheck(team.id, now, AssistOutcome.UPDATED, 1, 1, highlightId = item.id)
        val prefs = p.copy(greeting = false, hideScores = true)
        val feed = AssistFeedState(preferences = prefs, follows = listOf(team), highlights = listOf(item), activity = listOf(check))
        val cards = assistHomeCards(feed, emptyList(), night)
        val state = AssistHomeState(vm, prefs, night, cards, null, snapshot = feed) {}
        compose.setContent { MaterialTheme { AssistHomeWelcome(state, {}, true) {} } }
        compose.onNodeWithTag("assist_home_highlights").performClick()
        compose.onNodeWithText("Checking 1 of 2 · Toronto").assertIsDisplayed()
        compose.runOnIdle { checking.value = false }
        compose.onNodeWithText("Activity").performClick()
        compose.onNodeWithText("Open highlight").performScrollTo().performClick()
        compose.onNodeWithText("Reveal update").assertIsDisplayed()
        compose.onNodeWithText(item.title).assertDoesNotExist()
        compose.onNodeWithContentDescription("Close highlight").performClick()
        compose.onNodeWithText("Activity").assertIsSelected()
        compose.onNodeWithText("Open highlight").assertExists()
    }

    @Test fun homeOpensTheUnreadReminderAndKeepsHiddenNewsOutOfSemantics() {
        val vm = mockk<VirtualAssistViewModel>(relaxed = true)
        every { vm.error } returns ""
        val task = AssistItem("todo", AssistTask("p", 1L, unread = true, chat = 42), "Review release")
        val team = AssistFollow("nhl-tor", "Toronto", 1)
        val item = AssistHighlight("result", "score", "Toronto won", "4–2", "League", "", 1, Long.MAX_VALUE, "You follow Toronto", followId = team.id, deliveryId = "delivery")
        val prefs = p.copy(hideScores = true)
        val cards = assistHomeCards(AssistFeedState(preferences = prefs, follows = listOf(team), highlights = listOf(item)), listOf(task), night)
        val latest = cards.first()
        val state = AssistHomeState(vm, prefs, night, cards, latest) {}
        var opened = 0
        compose.setContent { MaterialTheme { AssistHomeWelcome(state, { opened = it }) {} } }
        compose.onNodeWithText("Review release").performClick()
        compose.runOnIdle { assertEquals(42, opened) }
        verify(exactly = 1) { vm.dismiss(task) }
        compose.onNodeWithTag("assist_welcome_stack").performTouchInput { swipeLeft() }
        compose.onNodeWithText("Toronto").assertIsDisplayed()
        compose.onNodeWithText("Toronto won").assertDoesNotExist()
        compose.onNodeWithText("4–2").assertDoesNotExist()
        compose.onNodeWithText("Toronto").performClick()
        compose.onNodeWithText("Reveal update").assertIsDisplayed()
        compose.onNodeWithText("4–2").assertDoesNotExist()
        verify(exactly = 0) { vm.ask(any(), any()) }
    }

    @Test fun stackedStoriesGiveTheHeadlineTwoLinesAndKeepTheSourceBehindSpoilerProtection() {
        val vm = mockk<VirtualAssistViewModel>(relaxed = true)
        every { vm.error } returns ""
        val team = AssistFollow("nhl-tor", "Toronto", 1)
        val item = AssistHighlight(
            "story", "news", "Toronto scores twice in the final period to force overtime", "",
            "www.example.org", "https://www.example.org/recap", night.toInstant().toEpochMilli(),
            Long.MAX_VALUE, "Following Toronto", followId = team.id, deliveryId = "delivery"
        )
        val card = AssistHomeCard(item, team)
        fun state(hidden: Boolean) = AssistHomeState(vm, p.copy(hideScores = hidden), night, listOf(card), card) {}
        val visible = assistStackCards(state(false), {}, {}).single()
        assertEquals(2, visible.titleLines)
        assertEquals("example.org · Checked 02:30", visible.subtitle)
        val hidden = mutableStateOf(true)
        compose.setContent { MaterialTheme { AssistHomeWelcome(state(hidden.value), {}) {} } }
        compose.onNodeWithText("Toronto").assertIsDisplayed()
        compose.onNodeWithText(item.title).assertDoesNotExist()
        compose.onNodeWithText(visible.subtitle).assertDoesNotExist()
        compose.runOnIdle { hidden.value = false }
        compose.onNodeWithText(visible.subtitle).assertIsDisplayed()
        compose.onNodeWithText(item.title).performClick()
        verify(exactly = 1) { vm.ask(item, any()) }
    }
}
