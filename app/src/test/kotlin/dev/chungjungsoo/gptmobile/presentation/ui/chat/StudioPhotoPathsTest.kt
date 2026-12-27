package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.ChatAttachment
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioPhotoPathsTest {
    private fun ready(path: String, mime: String = "image/png") =
        ChatAttachmentDraft.fromAttachment(ChatAttachment(path, "preview-$path", path, mime, 100L))

    @Test fun localExtractionPhotosStayOutOfBothStudiosAfterPrivacyChanges() {
        val local = ready("private.png")
        val drafts = listOf(ready("front.png"), local, ready("back.png"))
        val restricted = setOf(local.sourceFilePath)
        assertEquals(listOf("front.png", "back.png"), drafts.studioPhotoPaths(restricted))
        assertEquals(emptyList<String>(), listOf(local).studioPhotoPaths(restricted))
        assertEquals(3, drafts.size)
    }

    @Test fun onlyReadyPhotosReachTheFormInTheirOriginalOrder() {
        val drafts = listOf(
            ChatAttachmentDraft("loading.png"),
            ready("front.jpg", "image/jpeg"),
            ready("failed.png").copy(status = ChatAttachmentDraft.Status.Failed),
            ready("document.pdf", "application/pdf"),
            ready("back.png")
        )
        assertEquals(listOf("front.jpg", "back.png"), drafts.studioPhotoPaths(emptySet()))
    }
}
