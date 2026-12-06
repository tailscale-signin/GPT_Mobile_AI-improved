package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ChatAvailabilityNoticesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aChangedSearchTargetKeepsItsNoticeAndDismissesWithoutChoosingAProvider() {
        val notices = MutableStateFlow<String?>("The matching saved text changed.")
        val model = mockk<ChatViewModel>(relaxed = true)
        every { model.searchTargetNotice } returns notices
        every { model.freeProviderNotice } returns MutableStateFlow(null)
        every { model.clearSearchTargetNotice() } answers { notices.value = null }
        var choices = 0
        compose.setContent {
            MaterialTheme { ChatAvailabilityNotices(model) { choices++ } }
        }

        compose.onNodeWithText("Search result changed").assertIsDisplayed()
        compose.onNodeWithTag("conversation-search-target-unavailable").assertTextContains("The matching saved text changed.")
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("conversation-search-target-unavailable").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, choices) }
        verify(exactly = 1) { model.clearSearchTargetNotice() }
        verify(exactly = 0) { model.dismissFreeProviderNotice() }
    }

    @Test fun choosingAnotherProviderClearsItsNoticeBeforeOpeningSettingsAndKeepingADraftDoesNotNavigate() {
        val notices = MutableStateFlow<String?>("The provider is unavailable. Your draft is kept.")
        val model = mockk<ChatViewModel>(relaxed = true)
        val actions = mutableListOf<String>()
        every { model.searchTargetNotice } returns MutableStateFlow(null)
        every { model.freeProviderNotice } returns notices
        every { model.dismissFreeProviderNotice() } answers {
            notices.value = null
            actions += "dismiss"
        }
        compose.setContent {
            MaterialTheme { ChatAvailabilityNotices(model) { actions += "choose" } }
        }

        compose.onNodeWithText("Choose another provider").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("dismiss", "choose"), actions)
            notices.value = "The same draft is still available."
        }
        compose.onNodeWithText("Keep draft").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("dismiss", "choose", "dismiss"), actions) }
        verify(exactly = 0) { model.clearSearchTargetNotice() }
    }
}
