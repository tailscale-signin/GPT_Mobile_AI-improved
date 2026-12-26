package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w412dp-h800dp-mdpi")
class ResponseToolbarTest {
    @get:Rule val compose = createComposeRule()

    @Test fun revealingAndHidingControlsKeepsTheAnswerAndTheFollowingMessageInPlace() {
        var selected by mutableStateOf(2)
        var starred = 0
        compose.setContent {
            MaterialTheme {
                Column {
                    ResponseActionHost(
                        identity = selected,
                        toolbarIdentity = "same message",
                        reserveToolbar = true,
                        actions = listOf(BubbleAction("Star", Icons.Rounded.Star) { starred = selected }),
                        persistentChatId = null,
                        allowHighlight = false,
                        timestamp = "02:15 PM",
                        elapsed = "Worked for 5s",
                        revision = {
                            RevisionNavigation("$selected of 2", selected == 2, selected == 1, { selected-- }, { selected++ })
                        }
                    ) {
                        Text("Answer $selected", Modifier.fillMaxWidth().testTag("answer"))
                    }
                    Text("Next message", Modifier.testTag("next"))
                }
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val start = bounds("answer") to bounds("next")
        fun tap() = compose.onNodeWithTag("answer").performTouchInput { click() }
        compose.onNodeWithText("Worked for 5s").assertDoesNotExist()
        compose.onNodeWithText("2 of 2").assertDoesNotExist()
        tap()
        compose.onNodeWithText("Worked for 5s").assertIsDisplayed()
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        assertEquals(start, bounds("answer") to bounds("next"))
        assertTrue(bounds("response_time").right <= bounds("response_revisions").left)
        assertTrue(bounds("response_revisions").right <= bounds("response_actions").left)
        assertEquals(bounds("response_time").center.y, bounds("response_revisions").center.y, 1f)
        tap()
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        assertEquals(start, bounds("answer") to bounds("next"))
        tap()
        compose.onNodeWithContentDescription("Previous revision").performClick()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Star").performClick()
        compose.runOnIdle { assertEquals(1, starred) }
    }
}
