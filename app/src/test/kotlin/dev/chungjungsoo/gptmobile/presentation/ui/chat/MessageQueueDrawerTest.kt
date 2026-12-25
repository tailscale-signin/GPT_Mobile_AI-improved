package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MessageQueueDrawerTest {
    @get:Rule val compose = createComposeRule()
    private val draft = TextFieldState("Keep this draft")
    private val first = PendingPrompt("one", 1, "First question", "{}", 1)
    private val second = PendingPrompt("two", 1, "Second question", "{}", 2)
    private var rows by mutableStateOf(listOf(first, second))
    private var open by mutableStateOf(false)
    private lateinit var back: OnBackPressedDispatcher

    private fun mount() {
        compose.setContent {
            back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            MaterialTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    MessageQueueDrawer(
                        1, rows.size, open, false, 300.dp, true, draft, { open = it },
                        composer = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("input")) { Text(draft.text.toString()) } }
                    ) {
                        QueueManagement(
                            rows, emptyMap(), { null }, { _, _ -> error("No stale edit") }, {}, { _, _ -> },
                            { _, _ -> }, {}, { _, _ -> }, { _, _ -> }, { open = false }
                        )
                    }
                }
            }
        }
    }

    private fun pull(amount: Float) {
        compose.onNodeWithTag("input").performTouchInput {
            swipe(center, center.copy(y = center.y + height * amount), 400)
        }
    }

    @Test fun pullMovesComposerAboveWaitingTextAndShortDragsStayClosed() {
        mount()
        val input = compose.onNodeWithTag("input")
        val resting = input.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("show_prompt_queue").assertIsDisplayed()
        compose.onNodeWithText(first.text).assertDoesNotExist()
        pull(-0.30f)
        compose.onNodeWithText(first.text).assertDoesNotExist()
        pull(-1.8f)
        val moved = input.fetchSemanticsNode().boundsInRoot
        val queued = compose.onNodeWithText(first.text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(moved.top < resting.top && queued.top >= moved.bottom)
        pull(1.8f)
        compose.onNodeWithText(first.text).assertDoesNotExist()
        compose.runOnIdle { assertEquals("Keep this draft", draft.text.toString()) }
    }

    @Test fun selectionAndMultilineDraftHavePriorityAndBackCollapsesTheQueue() {
        mount()
        compose.runOnIdle { draft.edit { selection = TextRange(0, 4) } }
        pull(-1.8f)
        compose.onNodeWithText(first.text).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(TextRange(0, 4), draft.selection)
            draft.setTextAndPlaceCursorAtEnd("line 1\nline 2\nline 3")
        }
        pull(-1.8f)
        compose.onNodeWithText(first.text).assertDoesNotExist()
        compose.onNodeWithTag("show_prompt_queue").performClick()
        compose.onNodeWithText(first.text).assertIsDisplayed()
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithText(first.text).assertDoesNotExist()
        compose.runOnIdle { assertEquals("line 1\nline 2\nline 3", draft.text.toString()) }
    }

    @Test fun dispatchDuringEditLocksTheSnapshotWithoutAffectingTheNextItem() {
        mount()
        compose.onNodeWithTag("show_prompt_queue").performClick()
        compose.onNodeWithText(first.text).performClick()
        compose.onNodeWithTag("pending_queue_editor").performTextReplacement("Changed")
        compose.runOnIdle { rows = listOf(first.copy(userMessageId = 20), second) }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.runOnIdle { rows = listOf(second) }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText(second.text).assertIsDisplayed()
        compose.runOnIdle { rows = emptyList() }
        compose.onNodeWithTag("prompt_queue_drawer").assertDoesNotExist()
        compose.onNodeWithTag("show_prompt_queue").assertDoesNotExist()
    }
}
