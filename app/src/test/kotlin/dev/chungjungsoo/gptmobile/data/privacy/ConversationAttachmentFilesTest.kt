package dev.chungjungsoo.gptmobile.data.privacy

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConversationAttachmentFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlyUnsharedOwnedCopiesAreRemovedAndRepeatedCleanupIsSafe() {
        val root = temp.newFolder("attachments")
        val original = File(root, "message.pdf").apply { writeText("source") }
        val resized = File(root, "message-prepared.pdf").apply { writeText("prepared") }
        val external = temp.newFile("other-chat.pdf")
        val cleanup = ConversationAttachmentFiles(listOf(root)) { it == original.path }
        assertEquals(ConversationAttachmentFiles.Removal.SHARED, cleanup.remove(original.path))
        assertEquals(ConversationAttachmentFiles.Removal.REMOVED, cleanup.remove(resized.path))
        assertEquals(ConversationAttachmentFiles.Removal.ABSENT, cleanup.remove(resized.path))
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove(external.path))
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove(root.path))
        assertTrue(original.isFile && external.isFile && root.isDirectory)
    }

    @Test fun externalPathsAndLinkedFilesCannotRedirectDeletion() {
        val root = temp.newFolder("files")
        val other = temp.newFolder("files-backup")
        val target = File(other, "private.txt").apply { writeText("keep") }
        val link = File(root, "linked")
        val cleanup = ConversationAttachmentFiles(listOf(root)) { false }
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove(File(root, "../files-backup/private.txt").path))
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove("relative"))
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove("content://example/source"))
        assertEquals(ConversationAttachmentFiles.Removal.ABSENT, cleanup.remove(""))
        val hidden = File(root, "models/keep.bin").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove(hidden.path))
        assertEquals(ConversationAttachmentFiles.Removal.FAILED, cleanup.remove(root.path + "/invalid\u0000path"))
        Files.createSymbolicLink(link.toPath(), target.toPath())
        assertEquals(ConversationAttachmentFiles.Removal.EXTERNAL, cleanup.remove(link.path))
        assertTrue(target.isFile)
    }
}
