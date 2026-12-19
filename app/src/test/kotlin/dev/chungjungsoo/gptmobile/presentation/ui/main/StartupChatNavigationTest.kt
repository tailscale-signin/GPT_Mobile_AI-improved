package dev.chungjungsoo.gptmobile.presentation.ui.main

import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupChatNavigationTest {
    @Test
    fun coldLauncherOpensStartupFromChatList() {
        assertTrue(shouldOpenStartupChat(true, Route.CHAT_LIST, false))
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
