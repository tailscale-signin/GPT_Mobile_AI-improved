package dev.chungjungsoo.gptmobile.data.conversation

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.snapshotLatestAssistantRevision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResponseHighlightOwnerTest {
    @get:Rule val directory = TemporaryFolder()
    private val reply = MessageV2(id = 23, chatId = 7, platformType = "gateway:one", content = "Original", currentRunId = "run:1")
    private val marks = listOf(ResponseMark(responsePageKey("shared-response-v2", "prose:0:0", "Same passage"), 0, 3))

    private fun MessageV2.store() = ResponseHighlightStore.forResponse(
        directory.root,
        chatId,
        "$id:$platformType:${effectiveRunId().orEmpty()}:$activeRevisionIndex:",
        effectiveRunId(),
        highlightEditIndex()
    )

    private fun MessageV2.edit(text: String) = copy(
        content = text,
        revisions = listOf(requireNotNull(snapshotLatestAssistantRevision())) + revisions
    )

    @Test fun sameRunEditsStayIndependentAndKeepTheirOwnersAcrossRetries() {
        listOf("run:1", null, " ").forEachIndexed { index, run ->
            val original = reply.copy(id = index + 1, currentRunId = run)
            original.store().save(emptyList(), marks)
            val first = original.edit("Edited")
            assertEquals(emptyList<ResponseMark>(), first.store().load())
            val other = listOf(marks.single().copy(opacity = 90))
            first.store().save(emptyList(), other)
            val second = first.edit("Original")
            assertEquals(emptyList<ResponseMark>(), second.store().load())
            val retry = second.edit("Retry").copy(currentRunId = "offline")
            assertEquals(emptyList<ResponseMark>(), retry.store().load())
            assertEquals(marks, retry.copy(activeRevisionIndex = 2).store().load())
            val archived = retry.copy(activeRevisionIndex = 1).store()
            assertEquals(other, archived.load())
            archived.save(other, emptyList())
            assertThrows(IllegalStateException::class.java) { first.store().save(other, marks) }
            assertEquals(marks, original.store().load())
        }
    }

    @Test fun snippetPreflightFindsInkOnlyOnAnEditWithoutCreatingFiles() {
        val latest = reply.edit("Only this edit has highlights")
        val snippet = latest.copy(revisions = emptyList()).store()
        assertFalse(snippet.hasSavedFile())
        assertTrue(directory.root.listFiles().orEmpty().isEmpty())
        latest.store().save(emptyList(), marks)
        assertTrue(snippet.hasSavedFile())
        assertEquals(emptyList<ResponseMark>(), reply.store().load())
        assertEquals(marks, latest.store().load())
        latest.store().save(marks, emptyList())
        assertFalse(snippet.hasSavedFile())
    }

    @Test fun preflightNeverMigratesAndAnEditCannotClaimAnOlderFile() {
        val identity = "23:gateway:one:run:1:-1:"
        val old = ResponseHighlightStore(directory.root, reply.chatId, identity)
        old.save(emptyList(), marks)
        val source = directory.root.walk().single { it.isFile }
        val signal = old.changes.value
        assertTrue(reply.store().hasSavedFile())
        assertEquals(emptyList<ResponseMark>(), reply.edit("Edited").store().load())
        assertEquals(signal, old.changes.value)
        assertEquals(source, directory.root.walk().single { it.isFile })
        assertEquals(marks, old.load())
        val verified = reply.store()
        assertEquals(marks, verified.load())
        assertFalse(source.exists())
        verified.save(marks, emptyList())
        assertFalse(verified.hasSavedFile())
        ResponseHighlightStore.deleteChat(directory.root, reply.chatId)
        assertThrows(IllegalStateException::class.java) { verified.hasSavedFile() }
    }
}
