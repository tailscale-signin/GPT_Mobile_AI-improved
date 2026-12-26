package dev.chungjungsoo.gptmobile.presentation.ui.main

import dev.chungjungsoo.gptmobile.presentation.common.Route
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupChatNavigationTest {
    @Test
    fun highlightsOpenHomeWithoutReplacingSetupOrRoutingAnUnrelatedNotification() {
        assertEquals(Route.CHAT_LIST, assistHighlightDestination(ACTION_ASSIST_HIGHLIGHTS, homeAvailable = true))
        assertEquals(null, assistHighlightDestination(ACTION_ASSIST_HIGHLIGHTS, homeAvailable = false))
        assertEquals(null, assistHighlightDestination(null, homeAvailable = true))
        assertEquals(null, assistHighlightDestination("android.intent.action.MAIN", homeAvailable = true))
    }

    @Test
    fun coldLauncherOpensStartupFromChatList() {
        assertTrue(shouldOpenStartupChat(true, Route.CHAT_LIST, false))
    }

    @Test
    fun privateShortcutOpensAnEmptyChatWithoutChangingTheLauncherRoute() {
        val privateDraft = URI(Route.STARTUP_PRIVATE_CHAT)
        assertEquals("chat_room/0", privateDraft.path)
        assertEquals(listOf("startup=true", "startupPrivate=true"), privateDraft.query.split("&"))
        assertTrue(Route.CHAT_ROOM.contains("startupPrivate={startupPrivate}"))
        assertEquals("chat_room/0?startup=true", Route.STARTUP_CHAT)
    }

    @Test
    fun restoredActivityOrBackgroundReturnKeepsItsCurrentDestination() {
        assertFalse(shouldOpenStartupChat(false, Route.CHAT_LIST, false))
        assertFalse(shouldOpenStartupChat(false, Route.CHAT_ROOM, false))
    }

    @Test
    fun explicitNotificationOrShareDestinationTakesPrecedence() {
        assertFalse(shouldOpenStartupChat(true, Route.CHAT_LIST, true))
        assertFalse(shouldOpenStartupChat(true, Route.CHAT_ROOM, false))
    }

    @Test
    fun onboardingAndSettingsAreNeverReplacedByStartup() {
        listOf(null, Route.GET_STARTED, Route.MIGRATE_V2, Route.SETUP_COMPLETE, Route.SETTINGS).forEach {
            assertFalse(shouldOpenStartupChat(true, it, false))
        }
    }
}
