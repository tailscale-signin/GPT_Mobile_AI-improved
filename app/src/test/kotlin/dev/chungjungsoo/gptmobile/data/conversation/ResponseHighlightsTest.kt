package dev.chungjungsoo.gptmobile.data.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResponseHighlightsTest {
    @get:Rule val directory = TemporaryFolder()
    private val text = "Two words, two words 👍"
    private val page = responsePageKey("render 0", "page 1", text)

    @Test fun sharedOwnerSeparatesRevisionsAndPaintPreservesOtherColours() {
        assertEquals(highlightOwner("42:profile:run:1:"), highlightOwner("42:profile:run:1:source"))
        assertNotEquals(highlightOwner("42:profile:run:1:"), highlightOwner("42:profile:run:2:"))
        val yellow = listOf(ResponseMark(page, 0, 8))
        val painted = yellow.paintSelection(page, text, 2, 5, 0xFF00FF00.toInt(), "Notes")
        assertEquals(3, painted.size)
        val store = ResponseHighlightStore(directory.root, 2, "shared")
        store.save(emptyList(), painted)
        assertEquals(painted, store.load())
    }

    @Test fun reversedSelectionAndOverlapsOnlyAffectTheChosenOccurrence() {
        val marks = emptyList<ResponseMark>().editSelection(page, text, 20, 11, false)
        assertEquals(listOf(ResponseMark(page, 11, 20)), marks)
        val merged = marks.editSelection(page, text, 8, 15, false)
        assertEquals(listOf(ResponseMark(page, 8, 20)), merged)
        assertEquals(listOf(ResponseMark(page, 8, 10), ResponseMark(page, 14, 20)), merged.editSelection(page, text, 14, 10, true))
        assertEquals(emptyList<ResponseMark>(), merged.editSelection(page, text, 0, text.length, true))
    }

    @Test fun staleOrInvalidOffsetsAndSplitSurrogatesCannotBeApplied() {
        assertNotEquals(page, responsePageKey("render 0", "page 2", text))
        assertNotEquals(page, responsePageKey("render 1", "page 1", text))
        assertNotEquals(page, responsePageKey("render 0", "page 1", text + "!"))
        val marks = listOf(ResponseMark(page, 0, 2))
        listOf(-1, 0, text.lastIndex, text.length + 1).forEach { end ->
            assertEquals(marks, marks.editSelection(page, text, 0, end, false))
        }
        assertFalse(marks.first().matches(page, "A"))
    }

    @Test fun reopenPersistsOnlyOffsetsAndScopesThemToConversationAndRevision() {
        val original = ResponseHighlightStore(directory.root, 1, "revision one")
        val marks = listOf(ResponseMark(page, 0, 3))
        original.save(emptyList(), marks)
        val saved = directory.root.walk().single { it.isFile }
        assertFalse(saved.path.contains("revision"))
        assertFalse(saved.readText().contains("Two"))
        assertEquals(marks, ResponseHighlightStore(directory.root, 1, "revision one").load())
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore(directory.root, 1, "revision two").load())
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore(directory.root, 2, "revision one").load())
        original.save(marks, emptyList())
        assertFalse(saved.exists())
    }

    @Test fun staleEditsCannotUndoConcurrentChangesOrRecreateADeletedChat() {
        val original = ResponseHighlightStore(directory.root, 3, "latest")
        val stale = ResponseHighlightStore(directory.root, 3, "latest")
        val other = ResponseHighlightStore(directory.root, 30, "latest")
        val marks = listOf(ResponseMark(page, 0, 3))
        original.save(emptyList(), marks)
        other.save(emptyList(), marks)
        assertThrows(IllegalStateException::class.java) { stale.save(emptyList(), emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { original.save(marks, List(257) { marks.first() }) }
        assertEquals(marks, original.load())
        ResponseHighlightStore.deleteChat(directory.root, 3)
        assertThrows(IllegalStateException::class.java) { stale.save(emptyList(), marks) }
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore(directory.root, 3, "latest").load())
        assertEquals(marks, other.load())
    }
}
