package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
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
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.theme.LocalReadingMotionEnabled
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
        compose.onNodeWithText("02:15 PM").assertDoesNotExist()
        compose.onNodeWithText("2 of 2").assertDoesNotExist()
        tap()
        compose.onNodeWithText("02:15 PM").assertIsDisplayed()
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        assertEquals(start, bounds("answer") to bounds("next"))
        assertTrue(bounds("response_time").right <= bounds("response_revisions").left)
        assertTrue(bounds("response_revisions").right <= bounds("response_actions").left)
        assertEquals(bounds("response_time").center.y, bounds("response_revisions").center.y, 1f)
        assertEquals(bounds("response_time").center.y, bounds("response_actions").center.y, 1f)
        tap()
        compose.onNodeWithTag("response_actions").assertDoesNotExist()
        assertEquals(start, bounds("answer") to bounds("next"))
        tap()
        compose.onNodeWithContentDescription("Previous revision").performClick()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        compose.onNodeWithContentDescription("Star").performClick()
        compose.runOnIdle { assertEquals(1, starred) }
    }

    @Test fun promptTimeSlidesDownWhileTheTapPulseFinishesAheadOfTheControls() {
        lateinit var pulse: State<Float>
        compose.setContent {
            MaterialTheme {
                ResponseActionHost(
                    identity = "prompt",
                    actions = listOf(BubbleAction("Copy", Icons.Rounded.Star) {}),
                    persistentChatId = null,
                    allowHighlight = false,
                    reserveToolbar = true,
                    prompt = true,
                    timestamp = "01:11 PM"
                ) {
                    pulse = LocalChatTapPulse.current
                    Text("Prompt", Modifier.fillMaxWidth().testTag("prompt"))
                }
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("01:11 PM").assertDoesNotExist()
        val prompt = bounds("prompt")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("prompt").performTouchInput { click() }
        repeat(7) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        assertTrue(pulse.value > .5f)
        val early = bounds("response_time")
        compose.mainClock.advanceTimeBy(224)
        compose.waitForIdle()
        assertEquals(0f, pulse.value, .001f)
        compose.mainClock.advanceTimeBy(1_300)
        val shown = bounds("response_time")
        assertTrue(shown.top > early.top)
        assertTrue(shown.left > prompt.center.x)
        assertEquals(shown.center.y, bounds("response_actions").center.y, 1f)
        assertEquals(prompt, bounds("prompt"))
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("prompt").performTouchInput { click() }
        compose.onNodeWithText("01:11 PM").assertDoesNotExist()
    }

    @Test fun narrowToolbarOffersRemainingActionsInPlaceWithoutDecorativeMotion() {
        var chosen = 0
        lateinit var pulse: State<Float>
        compose.setContent {
            CompositionLocalProvider(LocalReadingMotionEnabled provides false) {
                MaterialTheme {
                    Column(Modifier.width(320.dp)) {
                        ResponseActionHost(
                            identity = "answer",
                            actions = (1..5).map { index -> BubbleAction("Action $index", Icons.Rounded.Star) { chosen = index } },
                            persistentChatId = null,
                            allowHighlight = false,
                            reserveToolbar = true,
                            timestamp = "02:15 PM",
                            revision = { RevisionNavigation("2 of 2", true, false, {}, {}) }
                        ) {
                            pulse = LocalChatTapPulse.current
                            Text(if (LocalChatControlsVisible.current) "Shown" else "Hidden", Modifier.fillMaxWidth().testTag("reply"))
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Hidden").assertIsDisplayed()
        compose.onNodeWithTag("reply").performTouchInput { click() }
        compose.onNodeWithText("Shown").assertIsDisplayed()
        assertEquals(0f, pulse.value, 0f)
        fun center(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.y
        assertEquals(center("response_time"), center("response_revisions"), 1f)
        assertEquals(center("response_time"), center("response_actions"), 1f)
        compose.onNodeWithTag("response_action_overflow").assertIsDisplayed().performClick()
        compose.onNodeWithText("Action 5").performClick()
        compose.runOnIdle { assertEquals(5, chosen) }
        compose.onNodeWithText("Hidden").assertIsDisplayed()
    }

    @Test fun singleVersionOmitsTheEntirePicker() {
        compose.setContent {
            RevisionNavigation("1 of 1", false, false, {}, {})
        }
        compose.onNodeWithTag("response_revisions").assertDoesNotExist()
        compose.onNodeWithText("1 of 1").assertDoesNotExist()
    }
}
