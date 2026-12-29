package dev.chungjungsoo.gptmobile.presentation.ui.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPhotoWorkflowTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private val destination = MutableStateFlow(ChatPhotoDestination("AI profile", "Xiaomi", true))
    private var inserted: String? = null
    private var reused: ChatAttachment? = null
    private var sent = 0
    private val requested = mutableListOf<Boolean>()
    private var openSetup = false
    private var missingVision = false
    private var ocr = "Gallery ticket"
    private var acceptInsert = true
    private val scanned = mutableListOf<String>()
    private var perPhoto: Map<String, String> = emptyMap()
    private val actions = ChatPhotoActions(
        destination,
        { reused = it },
        { attachment, describe ->
            scanned += attachment.displayName
            requested += describe
            if (describe && missingVision) throw ChatPhotoSetupRequired()
            if (describe) "Blue Earth" else perPhoto[attachment.displayName] ?: ocr
        },
        { _, value ->
            if (acceptInsert) inserted = value
            acceptInsert
        },
        { openSetup = true }
    )

    private fun photo(number: Int = 1): ChatAttachment {
        val dir = File(context.filesDir, "attachments").apply { mkdirs() }
        val file = File(dir, "sample-$number.png")
        val bmp = Bitmap.createBitmap(400, 320, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLUE)
        file.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bmp.recycle()
        return ChatAttachment(file.path, File(context.cacheDir, "chat-upload-missing.png").path, file.name, "image/png", file.length(), 400, 320)
    }

    private fun showDraft(count: Int = 1) {
        val drafts = (1..count).map { ChatAttachmentDraft.fromAttachment(photo(it)) }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChatPhotoActions provides actions) {
                    Column {
                        DraftPhotoRow(drafts, {}, {}, true)
                        Button(onClick = confirmPhotoRecipients(drafts) { sent++ }) { Text("Submit") }
                    }
                }
            }
        }
    }

    @Test fun realThumbnailFallsBackToPrivateSourceAndRejectsUnrelatedFiles() {
        val photo = photo()
        val image = runBlocking { loadChatPhoto(context, photo, 100) }
        assertEquals(100, image.bitmap?.width)
        assertEquals(80, image.bitmap?.height)
        val other = File(context.filesDir, "other.png")
        File(photo.localFilePath).copyTo(other)
        assertNull(readableChatImage(context, other.path))
        assertTrue(runBlocking { loadChatPhoto(context, photo.copy(localFilePath = other.path), 100) }.failed)
    }

    @Test fun defaultPathUsesOnlyActiveDestinationAndMultipleRecipientsNeedConfirmation() {
        showDraft()
        compose.onNodeWithText("Submit").performClick()
        compose.runOnIdle {
            assertEquals(1, sent)
            destination.value = ChatPhotoDestination("AI profile", "Xiaomi, Second", true, 2)
        }
        compose.onNodeWithText("Submit").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, sent) }
        compose.onNodeWithText("Submit").performClick()
        compose.onNodeWithText("Send photos").performClick()
        compose.runOnIdle {
            assertEquals(2, sent)
            destination.value = ChatPhotoDestination("Gateway", "Offline", false)
        }
        compose.onNodeWithText("Submit").performClick()
        compose.onNodeWithText("Gateway").assertIsNotEnabled()
        compose.onNodeWithText("AI profile").assertDoesNotExist()
        compose.onNodeWithText("Read text only").assertExists()
        compose.onNodeWithText("Describe photo").assertExists()
        compose.runOnIdle { assertEquals(2, sent) }
    }

    @Test fun reviewAndInsertOcrNeverSendsAndKeepsUserEdits() {
        showDraft()
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("Read text only").performScrollTo().performClick()
        compose.onNodeWithText("Read text on phone").performScrollTo().performClick()
        compose.onNodeWithTag("photo_local_result").performTextReplacement("Edited ticket")
        compose.onNodeWithText("Insert text only").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("Edited ticket", inserted)
            assertEquals(listOf(false), requested)
            assertEquals(0, sent)
        }
    }

    @Test fun emptyOcrRequiresSeparateDescriptionTapAndSetupNeverUploads() {
        destination.value = ChatPhotoDestination("On this phone", "No vision model", false)
        missingVision = true
        ocr = ""
        showDraft()
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("Read text on phone").performScrollTo().performClick()
        compose.onNodeWithText("No text found", substring = true).assertExists()
        compose.runOnIdle { assertEquals(listOf(false), requested) }
        compose.onNodeWithText("Describe on phone").performScrollTo().performClick()
        compose.onNodeWithText("Set up local vision").performScrollTo().performClick()
        compose.runOnIdle {
            assertTrue(openSetup)
            assertEquals(listOf(false, true), requested)
            assertNull(inserted)
            assertEquals(0, sent)
        }
    }

    @Test fun describeUsesOnlyLocalVisionAndDiscardPreservesTheDraft() {
        showDraft()
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("AI profile").assertExists()
        compose.onNodeWithText("Gateway").assertDoesNotExist()
        compose.onNodeWithText("Describe photo").performScrollTo().performClick()
        compose.onNodeWithText("Describe on phone").performScrollTo().performClick()
        compose.onNodeWithText("Blue Earth").assertExists()
        compose.onNodeWithText("Discard").performScrollTo().performClick()
        compose.onNodeWithTag("draft_photo_0").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(true), requested)
            assertNull(inserted)
            assertEquals(0, sent)
        }
    }

    @Test fun photoStripChangesTheActualLocalInputAndKeepsRemoteRouteSeparate() {
        destination.value = ChatPhotoDestination("Gateway", "Desk", true)
        showDraft(3)
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("Who sees these photos?").assertExists()
        compose.onNodeWithText("AI profile").assertDoesNotExist()
        compose.onNodeWithText("Gateway").assertExists()
        compose.onNodeWithContentDescription("Select photo 2 of 3").performClick()
        compose.onNodeWithText("Read text only").performScrollTo().performClick()
        compose.onNodeWithText("Read photo 2").performScrollTo().performClick()
        compose.onNodeWithText("Gallery ticket").assertExists()
        compose.runOnIdle {
            assertEquals(listOf("sample-2.png"), scanned)
            assertEquals(0, sent)
        }
    }

    @Test fun readAllPreservesOrderFlagsMissingPagesAndNeverSendsPhotos() {
        perPhoto = mapOf("sample-1.png" to "First", "sample-2.png" to " ", "sample-3.png" to "Third")
        showDraft(3)
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("Read text only").performScrollTo().performClick()
        compose.onNodeWithText("Read all 3 photos in order").performScrollTo().performClick()
        compose.onNodeWithText("No readable text from photo 2.").assertExists()
        compose.onNodeWithText("Insert text only").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("sample-1.png", "sample-2.png", "sample-3.png"), scanned)
            assertEquals("Photo 1\nFirst\n\nPhoto 3\nThird", inserted)
            assertEquals(listOf(false, false, false), requested)
            assertEquals(0, sent)
        }
    }

    @Test fun changedDraftRetainsLocalEditsWithoutReplacingNewAttachments() {
        acceptInsert = false
        showDraft()
        compose.onNodeWithTag("chat_photo_options").performClick()
        compose.onNodeWithText("Read text only").performScrollTo().performClick()
        compose.onNodeWithText("Read text on phone").performScrollTo().performClick()
        compose.onNodeWithTag("photo_local_result").performTextReplacement("Edited")
        compose.onNodeWithText("Insert text only").performScrollTo().performClick()
        compose.onNodeWithText("The draft changed", substring = true).assertExists()
        compose.onNodeWithText("Edited").assertExists()
        compose.runOnIdle {
            assertNull(inserted)
            assertEquals(0, sent)
        }
    }

    @Test fun failedPhotoCanBeRetriedOrRemovedWithoutOpeningTheViewer() {
        val drafts = listOf(ChatAttachmentDraft("missing.jpg", status = ChatAttachmentDraft.Status.Failed))
        val operations = mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Column {
                    DraftPhotoRow(drafts, { operations += "remove $it" }, { operations += "retry $it" }, false)
                }
            }
        }
        compose.onNodeWithContentDescription("Retry Photo 1 of 1").performClick()
        compose.onNodeWithContentDescription("Remove Photo 1 of 1").performClick()
        compose.onNodeWithTag("chat_photo_viewer").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("retry missing.jpg", "remove missing.jpg"), operations) }
    }

    @Test fun groupedPhotosOpenZoomAndReuseTheDisplayedImage() {
        val photos = (1..5).map(::photo)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalChatPhotoActions provides actions) {
                    ChatPhotoGrid(photos, Modifier.fillMaxWidth())
                }
            }
        }
        compose.onNodeWithText("+1").assertIsDisplayed()
        compose.onNodeWithTag("chat_photo_3").performClick()
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithContentDescription("Reset zoom").performClick()
        compose.onNodeWithTag("photo_gallery").performTouchInput { swipeLeft() }
        compose.onNodeWithText("sample-5.png").assertExists()
        compose.onNodeWithText("Use photo again").performClick()
        compose.runOnIdle {
            assertEquals(photos.last(), reused)
            assertEquals(0, sent)
        }
    }
}
