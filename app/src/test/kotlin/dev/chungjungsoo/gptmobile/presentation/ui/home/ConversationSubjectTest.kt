package dev.chungjungsoo.gptmobile.presentation.ui.home

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConversationSubjectTest {
    @get:Rule val compose = createComposeRule()

    @Test fun unreadDotFollowsShortOrEllipsizedTitleBeforePinAndDisappearsOnRead() {
        val unread = mutableStateOf(true)
        val title = mutableStateOf("A")
        compose.setContent {
            MaterialTheme { Box(Modifier.width(204.dp)) { ConversationSubject(title.value, unread.value, pinned = true) } }
        }
        val dot = compose.onNodeWithTag("unread_reply", useUnmergedTree = true)
        val pin = compose.onNodeWithContentDescription("Pinned", useUnmergedTree = true)
        fun verifyPlacement() {
            val text = compose.onNodeWithText(title.value, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val circle = dot.fetchSemanticsNode().boundsInRoot
            val icon = pin.fetchSemanticsNode().boundsInRoot
            assertTrue(circle.width > 0 && circle.width == circle.height)
            assertTrue(text.right < circle.left && circle.left - text.right <= circle.width)
            assertTrue(circle.right < icon.left && icon.left - circle.right <= circle.width)
        }
        verifyPlacement()
        compose.runOnIdle { title.value = "A long conversation subject ".repeat(12) }
        verifyPlacement()
        assertEquals("Unread reply", compose.onNodeWithText(title.value).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        compose.runOnIdle { unread.value = false }
        dot.assertDoesNotExist()
        pin.assertExists()
    }
}
