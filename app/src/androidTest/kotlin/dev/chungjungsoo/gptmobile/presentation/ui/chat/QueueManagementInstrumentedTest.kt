package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import dev.chungjungsoo.gptmobile.data.queue.FollowUpPhase
import dev.chungjungsoo.gptmobile.data.queue.FollowUpProgress
import dev.chungjungsoo.gptmobile.data.queue.PendingPrompt
import dev.chungjungsoo.gptmobile.data.queue.PendingPromptPayload
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class QueueManagementInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private val first = PendingPrompt("one", 1, "First question", "{}", 1)
    private val second = PendingPrompt("two", 1, "Second question", "{}", 2)
    private var rows by mutableStateOf(listOf(first, second))
    private var edit: Pair<PendingPrompt, String>? = null
    private var removed = emptyList<String>()
    private var paused = emptyList<String>()
    private var closed = false
    private val moves = mutableListOf<Pair<String, String>>()

    private fun show(progress: Map<String, FollowUpProgress> = emptyMap()) {
        compose.setContent {
            MaterialTheme {
                QueueManagement(
                    prompts = rows,
                    progress = progress,
                    receiptFor = { null },
                    onEdit = { snapshot, draft -> edit = snapshot to draft },
                    onRemove = { removed = listOf(it) },
                    onMove = { before, after ->
                        moves += before to after
                        rows = rows.reversed()
                    },
                    onPause = { id, _ -> paused = listOf(id) },
                    onDelete = { removed = it },
                    onMoveToEdge = { _, _ -> error("Unexpected edge move") },
                    onSetPaused = { ids, _ -> paused = ids },
                    onClose = { closed = true }
                )
            }
        }
    }

    @Test
    fun bothMoveDirectionsSendTheObservedOrderAndKeepTheFirstRowVisible() {
        show()
        compose.onNodeWithContentDescription("Move prompt 1 up").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move prompt 2 down").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Move prompt 2 up").performClick()
        compose.onNodeWithText(second.text).assertIsDisplayed()
        compose.onNodeWithContentDescription("Move prompt 1 down").performClick()
        compose.runOnIdle { assertEquals(listOf("one" to "two", "two" to "one"), moves) }
        compose.onNodeWithContentDescription("Back to answer").performClick()
        compose.runOnIdle { assertTrue(closed) }
    }

    @Test
    fun editorKeepsOriginalSnapshotAcrossReorderAndNeverSavesAnEmptyTextOnlyPrompt() {
        show()
        compose.onNodeWithText(first.text).performClick()
        compose.onNodeWithTag("pending_queue_editor").performTextReplacement(" ")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.runOnIdle { rows = listOf(second, first.copy(position = 3)) }
        compose.onNodeWithTag("pending_queue_editor").performTextReplacement("Revised")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(first to "Revised", edit) }
    }

    @Test
    fun clearingTheCaptionPreservesTheAttachmentSnapshot() {
        val file = ChatAttachment("notes.txt", "", "notes.txt", "text/plain", 32L)
        val attached = first.copy(payload = Json.encodeToString(PendingPromptPayload(attachments = listOf(file))))
        rows = listOf(attached)
        show()
        compose.onNodeWithText("notes.txt").performClick()
        compose.onNodeWithTag("pending_queue_editor").performTextReplacement("")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals(attached to "", edit) }
    }

    @Test
    fun staleEditorCannotOverwriteAChangedPrompt() {
        show()
        compose.onNodeWithText(second.text).performClick()
        compose.onNodeWithTag("pending_queue_editor").performTextReplacement("Local draft")
        compose.runOnIdle { rows = listOf(first, second.copy(text = "Newer text")) }
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertNull(edit) }
    }

    @Test
    fun lockedFollowUpAndLateArrivalsStayOutsideReviewedBatch() {
        show(mapOf(first.id to FollowUpProgress(first, FollowUpPhase.MERGING)))
        compose.onNodeWithContentDescription("Options for prompt 1").assertDoesNotExist()
        compose.onNodeWithContentDescription("Move prompt 2 up").assertIsNotEnabled()
        compose.onNodeWithText("Select").performClick()
        compose.onNodeWithContentDescription("Select all available prompts").performClick()
        compose.onNodeWithContentDescription("Pause").performClick()
        compose.runOnIdle { assertEquals(listOf(second.id), paused) }
        compose.onNodeWithContentDescription("Remove").performClick()
        compose.runOnIdle {
            assertTrue(removed.isEmpty())
            rows = rows + first.copy(id = "three", position = 3)
        }
        compose.onNodeWithText("Remove").performClick()
        compose.runOnIdle { assertEquals(listOf(second.id), removed) }
    }

    @Test
    fun expiredFollowUpAndInvalidMetadataCannotBeEditedOrMoved() {
        rows = listOf(first, second.copy(payload = "invalid"))
        show(mapOf(first.id to FollowUpProgress(first, FollowUpPhase.COUNTDOWN, 0L)))
        compose.onNodeWithContentDescription("Options for prompt 1").assertDoesNotExist()
        compose.onNodeWithContentDescription("Move prompt 2 up").assertDoesNotExist()
        compose.onNodeWithContentDescription("Options for prompt 2").performClick()
        compose.onNodeWithText("Edit").assertDoesNotExist()
        compose.onNodeWithText("Remove").assertExists()
    }

    @Test
    fun longQueueScrollsAndRemovingOnePromptRequiresConfirmation() {
        rows = List(40) { index -> first.copy(id = "row-$index", text = "Question $index", position = index.toLong()) }
        show()
        compose.onNodeWithTag("pending_queue").performScrollToIndex(39)
        compose.onNodeWithContentDescription("Options for prompt 40").performClick()
        compose.onNodeWithText("Remove").performClick()
        compose.runOnIdle { assertTrue(removed.isEmpty()) }
        compose.onNodeWithText("Remove").performClick()
        compose.runOnIdle { assertEquals(listOf("row-39"), removed) }
    }
}
