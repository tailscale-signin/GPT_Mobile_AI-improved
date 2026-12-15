package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@OptIn(ExperimentalMaterial3Api::class)
class ChatStartupToolbarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun startupAndReenteredHeaderHaveNoExtraNewChatButton() {
        val startup = mutableStateOf(true)
        var history = 0
        var created = 0
        compose.setContent {
            MaterialTheme {
                ChatTopBar("New chat", false, true, true, { history++ }, TopAppBarDefaults.pinnedScrollBehavior(), {}, {}, {}, expanded = false, onExpandedChange = {}, startup = startup.value, onNewChat = { created++ }) {}
            }
        }
        repeat(2) {
            compose.onNodeWithTag("chat_new_conversation").assertDoesNotExist()
            compose.onNodeWithContentDescription("New chat").assertDoesNotExist()
            compose.onNodeWithContentDescription("Chat history").assertIsDisplayed().performClick()
            compose.runOnIdle { startup.value = false }
            compose.onNodeWithTag("chat_new_conversation").assertDoesNotExist()
            compose.runOnIdle { startup.value = true }
        }
        compose.runOnIdle {
            assertEquals(2, history)
            assertEquals(0, created)
        }
    }

    @Test fun deliberateNewChatMenuActionRemainsAvailable() {
        var created = 0
        compose.setContent {
            MaterialTheme { ChatDropdownMenu(true, true, {}, {}, {}, onNewChat = { created++ }) }
        }
        compose.onNodeWithText("New chat").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, created) }
    }

    @Test fun conversationSettingsAreAvailableOnlyThroughExpandedHeaderAndOverflow() {
        val expanded = mutableStateOf(false)
        var opened = 0
        compose.setContent {
            MaterialTheme {
                ChatTopBar("Conversation", false, true, true, {}, TopAppBarDefaults.pinnedScrollBehavior(), {}, { opened++ }, {}, expanded = expanded.value, onExpandedChange = { expanded.value = it }) {}
            }
        }
        compose.onNodeWithContentDescription("Conversation settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_header_toggle").performClick()
        compose.onNodeWithTag("chat_header_settings").assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat_header_toggle").performClick()
        compose.onNodeWithTag("chat_header_settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_options").performClick()
        compose.onNodeWithTag("chat_menu_settings").assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat_menu_settings").assertDoesNotExist()
        compose.runOnIdle { assertEquals(2, opened) }
    }
}
