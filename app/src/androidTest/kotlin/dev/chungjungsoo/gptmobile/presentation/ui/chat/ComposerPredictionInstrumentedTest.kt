package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalComposeUiApi::class)
class ComposerPredictionInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val input = TextFieldState()
    private val item = ComposerPrediction("chat:1", "Double check and enhance", "You often ask for a second review.")
    private var suggestion by mutableStateOf<ComposerPrediction?>(item)
    private var running by mutableStateOf(false)
    private val accepted = mutableListOf<ComposerPrediction>()
    private val dismissed = mutableListOf<ComposerPrediction>()
    private var sends = 0
    private val editor get() = compose.onNodeWithTag("chat_message_input")
    private val ghost get() = compose.onNodeWithTag("prediction_ghost", useUnmergedTree = true)
    private val connection = AtomicReference<InputConnection>()
    private val restartKeyboard = AtomicReference<() -> InputConnection>()

    private fun showEditor() {
        // Capture the editor's real input connection. Text semantics alone cannot simulate an IME batch.
        val keyboard = PlatformTextInputInterceptor { request, _ ->
            restartKeyboard.set { request.createInputConnection(EditorInfo()).also(connection::set) }
            restartKeyboard.get().invoke()
            awaitCancellation()
        }
        compose.setContent {
            MaterialTheme {
                InterceptPlatformTextInput(keyboard) {
                    ChatInputBox(
                        inputState = input,
                        prediction = suggestion,
                        isRunning = running,
                        onPredictionAccepted = { accepted += it },
                        onPredictionDismissed = { dismissed += it },
                        onSendButtonClick = { sends++ }
                    )
                }
            }
        }
    }

    private fun focus() {
        editor.performClick().assertIsFocused()
        compose.waitUntil(5_000) { connection.get() != null }
    }

    @Test
    fun physicalSpaceInsertsOnceAndSendStaysExplicit() {
        showEditor()
        ghost.assertIsDisplayed()
        compose.onNodeWithTag("chat_send").assertIsNotEnabled()
        focus()
        compose.runOnIdle { assertTrue(input.text.isEmpty()) }
        editor.performKeyInput {
            keyDown(Key.Spacebar)
            keyUp(Key.Spacebar)
        }
        ghost.assertDoesNotExist()
        compose.onNodeWithTag("chat_send").assertIsEnabled()
        compose.runOnIdle {
            assertEquals(item.text, input.text.toString())
            assertEquals(TextRange(item.text.length), input.selection)
            assertEquals(listOf(item), accepted)
            assertEquals(0, sends)
        }
        editor.performTextInput(" the layout")
        compose.runOnIdle { assertEquals(item.text + " the layout", input.text.toString()) }
        compose.onNodeWithTag("chat_send").performClick()
        compose.runOnIdle { assertEquals(1, sends) }
    }

    @Test
    fun androidImeSpaceInBatchUsesCurrentTurnAndLeavesLaterSpacesAlone() {
        showEditor()
        focus()
        compose.runOnIdle {
            // One focused Compose session may serve successive Android input connections.
            val closed = connection.get()
            closed.closeConnection()
            assertFalse(closed.deleteSurroundingTextInCodePoints(1, 0))
            assertFalse(closed.commitText(" ", 1))
            val old = restartKeyboard.get().invoke()
            restartKeyboard.get().invoke()
            assertFalse(old.deleteSurroundingText(1, 0))
            assertFalse(old.setComposingText("x", 1))
            assertFalse(old.commitText(" ", 1))
            assertFalse(old.performEditorAction(EditorInfo.IME_ACTION_SEND))
            assertFalse(old.setSelection(0, 0))
            assertFalse(old.performContextMenuAction(android.R.id.selectAll))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                assertFalse(old.replaceText(0, 0, "stale", 1, null))
            }
            old.closeConnection()
            assertTrue(input.text.isEmpty())
            assertTrue(accepted.isEmpty())
            assertTrue(dismissed.isEmpty())
        }
        ghost.assertIsDisplayed()
        val keyboard = connection.get()
        val next = item.copy(id = "chat:2", text = "Check all 9 modes")
        compose.runOnIdle { suggestion = next }
        compose.runOnIdle {
            assertTrue(keyboard === connection.get())
            keyboard.beginBatchEdit()
            keyboard.commitText(" ", 1)
            keyboard.endBatchEdit()
        }
        compose.runOnIdle {
            assertEquals(next.text, input.text.toString())
            assertEquals(listOf(next), accepted)
            assertEquals(0, sends)
            connection.get().commitText(" ", 1)
        }
        compose.runOnIdle { assertEquals(next.text + " ", input.text.toString()) }
    }

    @Test
    fun backspaceDismissesAndAComposingSpaceRemainsLiteral() {
        showEditor()
        focus()
        compose.runOnIdle { connection.get().deleteSurroundingText(1, 0) }
        ghost.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(item), dismissed)
            assertTrue(input.text.isEmpty())
            suggestion = item.copy(id = "chat:2")
        }
        ghost.assertIsDisplayed()
        compose.runOnIdle {
            connection.get().setComposingText(" ", 1)
            connection.get().finishComposingText()
        }
        ghost.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(" ", input.text.toString())
            assertTrue(accepted.isEmpty())
        }
    }

    @Test
    fun explanationDoesNotAcceptAndTouchAlternativeCreatesAnEditableDraft() {
        showEditor()
        compose.onNodeWithTag("prediction_why").performClick()
        compose.onNodeWithText(item.explanation, substring = true).assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        // Android can remove the dialog from semantics before the host regains
        // window focus. The editor rejects touches until that handoff completes.
        compose.onNodeWithText(item.explanation, substring = true).assertDoesNotExist()
        compose.waitUntil(5_000) { compose.runOnIdle { compose.activity.hasWindowFocus() } }
        compose.runOnIdle {
            assertTrue(input.text.isEmpty())
            assertTrue(accepted.isEmpty())
        }
        compose.onNodeWithTag("prediction_accept").assertIsDisplayed().assertIsEnabled().performClick()
        editor.assertIsFocused()
        compose.runOnIdle {
            assertEquals(listOf(item), accepted)
            assertEquals(item.text, input.text.toString())
            assertEquals(0, sends)
        }
    }

    @Test
    fun typingNeverGetsOverwrittenByLatePredictionsOrGenerationChanges() {
        showEditor()
        focus()
        editor.performTextInput(" ")
        ghost.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(" ", input.text.toString())
            assertTrue(accepted.isEmpty())
            input.edit { replace(0, length, "") }
        }
        ghost.assertDoesNotExist()
        compose.runOnIdle {
            suggestion = item.copy(id = "chat:2")
            running = true
        }
        ghost.assertDoesNotExist()
        editor.performTextInput("My own reply")
        compose.runOnIdle { running = false }
        ghost.assertDoesNotExist()
        compose.runOnIdle {
            assertEquals("My own reply", input.text.toString())
            assertTrue(accepted.isEmpty())
            assertEquals(0, sends)
        }
    }
}
