package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.workspace.AssistFollow
import dev.chungjungsoo.gptmobile.data.workspace.AssistPreferences
import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistSettingsTest {
    @Test fun searchFindsTheSameDestinationInSettingsAndThePluginList() {
        for (query in listOf("Virtual Assist", "team scores", "nearby deals", "holiday greetings", "reminders")) {
            val entry = SettingsSearchRegistry.search(query).single { it.key == "virtual-assist" }
            assertEquals(SettingsSearchDestination.TOOLS, entry.destination)
            assertEquals(Route.VIRTUAL_ASSIST, toolSettingsRoute(entry.focus))
            assertTrue(matchesAssistSearch(query))
        }
        assertTrue(matchesAssistSearch("  "))
        assertEquals(Route.TOOL_CONNECTIONS, toolSettingsRoute(""))
        assertEquals(Route.TOOL_CONNECTIONS, toolSettingsRoute("virtual-assist-invalid"))
        assertFalse(matchesAssistSearch("geology"))
    }

    @Test fun setupNeverInfersPublicConsentFromUnrelatedChoices() {
        val initial = AssistPreferences().forSetup(memoryReady = true)
        assertTrue(initial.greeting)
        assertFalse(initial.learning || initial.autoTeams || initial.nearby || initial.deals)
        assertFalse(initial.autoTopics)
        val interests = initial.copy(autoTopics = true, learning = true, expandedTopics = true)
        assertFalse(interests.forSetup(memoryReady = false).expandedTopics)
        assertFalse(interests.withLearning(false).withLearning(true).expandedTopics)
        assertTrue(interests.forSetup(memoryReady = true).expandedTopics)
        assertFalse(interests.forSetup(memoryReady = false).autoTopics)
        assertFalse(interests.withLearning(false).withLearning(true).autoTopics)
        assertTrue(interests.forSetup(memoryReady = true).autoTopics)
        val teamsOnly = interests.copy(autoTeams = true).forSetup(memoryReady = true, interestsReady = false)
        assertFalse(teamsOnly.autoTopics || teamsOnly.expandedTopics)
        assertTrue(teamsOnly.autoTeams)
        val chosen = initial.copy(autoTeams = true, learning = true, area = " Les Açores ", deals = true)
        val unavailable = chosen.forSetup(memoryReady = false)
        assertEquals("", unavailable.area)
        assertFalse(unavailable.autoTeams || unavailable.deals)
        val allowed = chosen.copy(nearby = true).forSetup(memoryReady = true)
        assertTrue(allowed.autoTeams && allowed.nearby)
        assertEquals("Les Açores", allowed.area)
        assertFalse(allowed.deals)
        assertFalse(allowed.withLearning(false).withLearning(true).autoTeams)
    }

    @Test fun invalidOrMissingAreaNeverActivatesPublicSearch() {
        for (area in listOf("", "   ", "7", "-1.2,43", "York\nToronto", "https://example.com", "x".repeat(101))) {
            assertFalse(validAssistArea(area))
            val setup = AssistPreferences(nearby = true, area = area).forSetup(memoryReady = true)
            assertEquals("", setup.area)
            assertFalse(setup.nearby)
        }
        assertTrue(validAssistArea("The Junction, Toronto"))
        assertTrue(validAssistArea("São Miguel"))
    }

    @Test fun scheduleDistinguishesRemindersOneTimeAndRecurringPublicSearch() {
        val reminder = requireNotNull(assistSchedule(AssistTaskType.REMINDER, "p", "15", 0, 100L))
        assertEquals(900100L, reminder.due)
        assertFalse(reminder.search)
        val once = requireNotNull(assistSchedule(AssistTaskType.ONCE, "p", "60", 24, 100L))
        assertEquals(3600100L, once.due)
        assertEquals(0L, once.hours)
        assertTrue(once.search)
        for (hours in listOf(6L, 24L, 168L)) {
            val recurring = requireNotNull(assistSchedule(AssistTaskType.REPEAT, "p", "", hours, 100L))
            assertEquals(100L, recurring.due)
            assertTrue(recurring.search)
            assertEquals(hours, recurring.hours)
        }
        assertNull(assistSchedule(AssistTaskType.REPEAT, "p", "", 1L, 0L))
        assertNull(assistSchedule(AssistTaskType.ONCE, "", "10", 0L, 0L))
        assertNull(assistSchedule(AssistTaskType.REMINDER, "p", "-1", 0L, 0L))
        assertNull(assistSchedule(AssistTaskType.REMINDER, "p", "525601", 0L, 0L))
    }

    @Test fun statusExplainsPausedAndCompletedFollowsAndDoesNotRevealScores() {
        val team = AssistFollow("nba:1", "Toronto Raptors", System.currentTimeMillis(), sourceChat = 2, finals = listOf("one"))
        val settings = AssistPreferences(learning = true, autoTeams = true)
        assertEquals("1 of 3 results · 2 left", team.statusLabel(settings, true))
        assertEquals("Automatic updates paused", team.statusLabel(settings, false))
        assertEquals("Automatic updates paused", team.statusLabel(settings.withLearning(false), true))
        assertEquals("Ended after 30 days without a result", team.copy(started = 1L).statusLabel(settings, true))
        assertEquals("Paused", team.copy(paused = true).statusLabel(settings, true))
        assertEquals("Following until you stop", team.copy(pinned = true).statusLabel(settings, false))
        assertEquals("Finished · 3 of 3 results", team.copy(finals = listOf("one", "two", "three")).statusLabel(settings, true))
    }
}
