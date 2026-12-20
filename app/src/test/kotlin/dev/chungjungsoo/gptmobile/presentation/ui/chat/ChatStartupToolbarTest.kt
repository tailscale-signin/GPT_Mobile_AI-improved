package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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

    @Test fun savedConversationOffersANewPrivateChatWithoutChangingHistory() {
        var opened = 0
        compose.setContent {
            MaterialTheme {
                dev.chungjungsoo.gptmobile.presentation.common.ComposerPrivacyControl(
                    selected = false,
                    locked = false,
                    enabled = true,
                    onChanged = { error("An existing conversation must stay unchanged") },
                    onNewPrivateChat = { opened++ }
                )
            }
        }
        compose.onNodeWithTag("chat_startup_privacy").assertDoesNotExist()
        compose.onNodeWithTag("chat_start_private").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("chat_privacy_options").assertIsEnabled()
        compose.onNodeWithText("unverified", substring = true, ignoreCase = true).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun deliberateNewChatMenuActionRemainsAvailable() {
        var created = 0
        compose.setContent {
            MaterialTheme { ChatDropdownMenu(true, true, {}, {}, {}, onNewChat = { created++ }) }
        }
        compose.onNodeWithText("New chat").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, created) }
    }

    @Test fun conversationSettingsAreHiddenUntilEitherMenuOpensAndBothUseTheSameAction() {
        val expanded = mutableStateOf(false)
        var settingsOpened = 0
        compose.setContent {
            MaterialTheme {
                ChatTopBar(
                    title = "Saved chat",
                    isTitleCustomized = false,
                    isMenuItemEnabled = true,
                    isModelItemEnabled = true,
                    onBackAction = {},
                    scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                    onChatTitleItemClick = {},
                    onChatModelItemClick = { settingsOpened++ },
                    onExportChatItemClick = {},
                    expanded = expanded.value,
                    onExpandedChange = { expanded.value = it }
                ) {}
            }
        }
        compose.onNodeWithContentDescription("Conversation settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_header_conversation_settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_overflow_conversation_settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_header_toggle").performClick()
        compose.onNodeWithTag("chat_header_conversation_settings").assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, settingsOpened) }

        compose.onNodeWithTag("chat_options").performClick()
        compose.onNodeWithTag("chat_header_conversation_settings").assertDoesNotExist()
        compose.onNodeWithTag("chat_overflow_conversation_settings").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("chat_overflow_conversation_settings").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(false, expanded.value)
            assertEquals(2, settingsOpened)
        }
    }

    @Test fun profileAvailabilityGatesBothSettingsRoutesIndependentlyOfSavedHistory() {
        val expanded = mutableStateOf(false)
        val profileAvailable = mutableStateOf(false)
        var settingsOpened = 0
        compose.setContent {
            MaterialTheme {
                ChatTopBar(
                    title = "New chat",
                    isTitleCustomized = false,
                    isMenuItemEnabled = false,
                    isModelItemEnabled = profileAvailable.value,
                    onBackAction = {},
                    scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(),
                    onChatTitleItemClick = {},
                    onChatModelItemClick = { settingsOpened++ },
                    onExportChatItemClick = {},
                    expanded = expanded.value,
                    onExpandedChange = { expanded.value = it }
                ) {}
            }
        }
        compose.onNodeWithTag("chat_header_toggle").performClick()
        compose.onNodeWithTag("chat_header_conversation_settings").assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { profileAvailable.value = true }
        compose.onNodeWithTag("chat_header_conversation_settings").assertIsEnabled()
        compose.onNodeWithTag("chat_options").performClick()
        compose.onNodeWithTag("chat_overflow_conversation_settings").assertIsDisplayed().assertIsEnabled()
        compose.runOnIdle { profileAvailable.value = false }
        compose.onNodeWithTag("chat_overflow_conversation_settings").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, settingsOpened) }
    }
}
