package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import androidx.compose.foundation.text.input.TextFieldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ComposerPredictionTest {
    private val input = TextFieldState()
    private val first = ComposerPrediction("turn-1", "Double check and enhance", "Previous reviews")
    private var current: ComposerPrediction? = first
    private var focused = true
    private val accepts = mutableListOf<ComposerPrediction>()
    private val dismissals = mutableListOf<ComposerPrediction>()
    private val editor = PredictionEditor(input, { current }, { focused }, { accepts += it }, { dismissals += it })

    @Test
    fun staleTouchAndBlockedKeyboardCannotInsertOrDismissTheNextTurn() {
        val next = first.copy(id = "turn-2")
        current = next
        assertFalse(editor.accept(first))
        assertFalse(editor.dismiss(first))
        focused = false
        assertFalse(editor.accept(next))
        assertFalse(editor.imeBackspace(1, 0))
        focused = true
        editor.explain(next)
        assertFalse(editor.accept(next))
        editor.explain(null)
        assertTrue(input.text.isEmpty())
        assertTrue(dismissals.isEmpty())
        assertTrue(editor.accept(next))
        assertEquals(listOf(next), accepts)
        assertEquals(first.text, input.text.toString())
    }

    @Test
    fun failedImeCommitKeepsThePredictionAndNeverReportsAnAcceptance() {
        assertFalse(editor.imeCommit(" ", 1) { false })
        assertEquals(first, editor.visible)
        assertTrue(accepts.isEmpty())
        assertTrue(input.text.isEmpty())
    }

    @Test
    fun withdrawingAnOfferWhileTypingDoesNotRestoreItAfterErasure() {
        editor.observeDraft(first.id, false)
        current = null
        editor.observeDraft(null, true)
        current = first
        editor.observeDraft(first.id, false)
        assertNull(editor.visible)
        assertTrue(dismissals.isEmpty())
        current = first.copy(id = "turn-2")
        assertEquals(current, editor.visible)
    }

    @Test
    fun nonSpaceImeInputAndSelectionEditsAreUnchanged() {
        val text = "  My reply\n"
        var committed: CharSequence? = null
        assertTrue(
            editor.imeCommit(text, 1) {
                committed = it
                true
            }
        )
        assertEquals(text, committed)
        assertTrue(accepts.isEmpty())
        assertTrue(dismissals.isEmpty())
        assertNull(editor.visible)
        input.edit { append(" ") }
        current = first.copy(id = "turn-2")
        assertNull(editor.visible)
        assertFalse(editor.accept(requireNotNull(current)))
        assertEquals(" ", input.text.toString())
    }
}
