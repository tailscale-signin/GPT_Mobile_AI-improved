package dev.chungjungsoo.gptmobile.data.conversation

import java.io.DataOutputStream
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

    @Test fun paintPreservesOpacityAndColourOnBothSidesOfSelection() {
        val pink = ResponseMark(page, 0, 10, 0xFFF48FB1.toInt(), "Ideas", 100)
        val green = ResponseMark(page, 10, 14, 0xFF66BB6A.toInt(), "Next", 15)
        val painted = listOf(pink, green).paintSelection(page, text, 6, 2, 0xB29AFF, "Lavender", 37)
        val newMark = ResponseMark(page, 2, 6, 0xFFB29AFF.toInt(), "Lavender", 37)
        assertEquals(listOf(pink.copy(end = 2), pink.copy(start = 6), green, newMark), painted)
        val store = ResponseHighlightStore.forResponse(directory.root, 1, "12:local:run:0:")
        store.save(emptyList(), painted)
        assertEquals(painted, ResponseHighlightStore.forResponse(directory.root, 1, "12:::0:other").load())
        assertThrows(IllegalArgumentException::class.java) { store.save(painted, listOf(pink.copy(opacity = 101))) }
        assertThrows(IllegalArgumentException::class.java) { store.save(painted, listOf(pink.copy(opacity = 14))) }
        assertEquals(painted, store.load())
    }

    @Test fun virtualBlockHintsPersistThroughPaintSplitEraseAndReopen() {
        val source = ResponseMark(page, 0, 10, block = 37)
        val painted = listOf(source).paintSelection(page, text, 3, 7, 0xFF66BB6A.toInt(), "Next", block = 37)
        assertEquals(listOf(37, 37, 37), painted.map { it.block })
        val erased = painted.editSelection(page, text, 4, 6, true)
        assertEquals(listOf(37, 37, 37, 37), erased.map { it.block })
        val store = ResponseHighlightStore.forResponse(directory.root, 2, "12:local:run:0:")
        store.save(emptyList(), erased)
        assertEquals(erased, ResponseHighlightStore.forResponse(directory.root, 2, "12:::0:").load())
        assertThrows(IllegalArgumentException::class.java) { store.save(erased, listOf(source.copy(block = -2))) }
        assertEquals(erased, store.load())
    }

    @Test fun inversionIsOptInAndSurvivesReopeningOnlyForTheSelectedRange() {
        val store = ResponseHighlightStore(directory.root, 27, "selection")
        val normal = ResponseMark(page, 0, 3)
        assertEquals(100, normal.opacity)
        assertFalse(normal.invert)
        val marks = listOf(normal, normal.copy(start = 4, end = 6, invert = true))
        store.save(emptyList(), marks)
        assertEquals(marks, ResponseHighlightStore(directory.root, 27, "selection").load())
        store.save(marks, listOf(normal))
        assertEquals(listOf(normal), store.load())
    }

    @Test fun readsBothOldBinaryFormatsAndPreservesColoursWhenChangingStrength() {
        listOf(false, true).forEach { colored ->
            val root = directory.newFolder()
            val raw = "31:provider:run:0:original"
            val store = ResponseHighlightStore(root, 1, raw)
            val mark = if (colored) ResponseMark(page, 0, 4, 0xFF55DD88.toInt(), "Reference") else ResponseMark(page, 0, 4)
            store.save(emptyList(), listOf(mark))
            val source = root.walk().single { it.isFile }
            DataOutputStream(source.outputStream()).use { output ->
                output.writeInt(if (colored) -1 else 1)
                output.writeUTF(mark.page)
                output.writeInt(mark.start)
                output.writeInt(mark.end)
                if (colored) {
                    output.writeInt(mark.color)
                    output.writeUTF(mark.label)
                }
            }
            val migrated = ResponseHighlightStore.forResponse(root, 1, raw)
            // Those files were always drawn at this strength. A new default must not make old marks darker.
            val restored = mark.copy(opacity = 48)
            assertEquals(listOf(restored), migrated.load())
            assertFalse(source.exists())
            val changed = listOf(restored.copy(opacity = 63))
            migrated.save(listOf(restored), changed)
            assertEquals(changed, ResponseHighlightStore.forResponse(root, 1, "31:::0:").load())
        }
    }

    @Test fun canonicalOwnerHandlesColonsAndNeverRestoresErasedLegacyInk() {
        val first = "42:gateway:device:run:part:4:original"
        val second = "42:provider:run:4:"
        assertEquals(highlightOwner(second), highlightOwner(first))
        assertNotEquals(highlightOwner(second), highlightOwner("42:gateway:device:run:part:5:original"))
        val marks = listOf(ResponseMark(page, 0, 3))
        listOf(first, second).forEach {
            ResponseHighlightStore(directory.root, 2, it).save(emptyList(), marks)
        }
        val chat = ResponseHighlightStore.forResponse(directory.root, 2, first)
        assertEquals(marks, chat.load())
        chat.save(marks, emptyList())
        val favorite = ResponseHighlightStore.forResponse(directory.root, 2, second)
        assertEquals(emptyList<ResponseMark>(), favorite.load())
        val opaque = ResponseHighlightStore.forResponse(directory.root, 2, "opaque")
        opaque.save(emptyList(), marks)
        assertEquals(marks, ResponseHighlightStore.forResponse(directory.root, 2, "opaque").load())
    }

    @Test fun runFollowsTheReplyWhenRetriesReuseLatestAndShiftHistoricalPositions() {
        val latest = "42:gateway:device:display:token:-1:source"
        val run = "persisted:run:one"
        val marks = listOf(ResponseMark(page, 0, 3, opacity = 62, block = 6))
        val chat = ResponseHighlightStore.forResponse(directory.root, 2, latest, run)
        chat.save(emptyList(), marks)
        val saved = directory.root.walk().single { it.isFile }
        assertFalse(saved.path.contains(run))
        assertFalse(saved.readText().contains(run))
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(directory.root, 2, latest).load())
        val retry = ResponseHighlightStore.forResponse(directory.root, 2, latest, "persisted:run:two")
        assertEquals(emptyList<ResponseMark>(), retry.load())
        retry.save(emptyList(), listOf(ResponseMark(page, 4, 9)))
        val history = ResponseHighlightStore.forResponse(directory.root, 2, "42:::0:", run)
        val favorite = ResponseHighlightStore.forResponse(directory.root, 2, "42:gateway:device::1:", run)
        assertEquals(marks, history.load())
        assertEquals(marks, favorite.load())
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(directory.root, 2, "43:::0:", run).load())
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(directory.root, 3, "42:::0:", run).load())
        favorite.save(marks, emptyList())
        assertThrows(IllegalStateException::class.java) { history.save(marks, marks) }
        assertEquals(emptyList<ResponseMark>(), chat.load())
        assertEquals(listOf(ResponseMark(page, 4, 9)), retry.load())
        ResponseHighlightStore.deleteChat(directory.root, 2)
        assertThrows(IllegalStateException::class.java) { chat.save(emptyList(), marks) }
    }

    @Test fun migratingSharedOrRawFilesRetiresTheOldSlotAndRejectsStaleEditors() {
        listOf(false, true).forEach { shared ->
            val root = directory.newFolder()
            val original = "42:gateway:app:run:one:-1:original"
            val alternate = "42:archive::stop:-1:"
            val old = if (shared) ResponseHighlightStore.forResponse(root, 2, original) else ResponseHighlightStore(root, 2, original)
            val marks = listOf(ResponseMark(page, 0, 3))
            old.save(emptyList(), marks)
            ResponseHighlightStore(root, 2, alternate).save(emptyList(), listOf(ResponseMark(page, 4, 9)))
            val active = ResponseHighlightStore.forResponse(root, 2, original, "run:one")
            val before = active.changes.value
            assertEquals(marks, active.load())
            assertEquals(before + 1, active.changes.value)
            assertThrows(IllegalStateException::class.java) { old.save(marks, emptyList()) }
            val favorite = ResponseHighlightStore.forResponse(root, 2, alternate, "run:one")
            assertEquals(marks, favorite.load())
            favorite.save(marks, emptyList())
            assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(root, 2, "42:::0:", "run:one").load())
            assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(root, 2, alternate, "run:two").load())
            assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(root, 2, alternate).load())
        }
    }

    @Test fun runLookupRespectsEarlierErasureAndBlankRunIdsStillUseSharedOwner() {
        val latest = "42:gateway:app:run:one:-1:original"
        val alternate = "42:archive::stop:-1:"
        val marks = listOf(ResponseMark(page, 0, 3))
        ResponseHighlightStore(directory.root, 2, alternate).save(emptyList(), marks)
        val original = ResponseHighlightStore.forResponse(directory.root, 2, latest, " ")
        original.save(emptyList(), marks)
        val reader = ResponseHighlightStore.forResponse(directory.root, 2, alternate)
        assertEquals(marks, reader.load())
        reader.save(marks, emptyList())
        val stable = ResponseHighlightStore.forResponse(directory.root, 2, alternate, "run:one")
        assertEquals(emptyList<ResponseMark>(), stable.load())
        stable.save(emptyList(), marks)
        assertEquals(emptyList<ResponseMark>(), ResponseHighlightStore.forResponse(directory.root, 2, latest, "run:two").load())
    }

    @Test fun distinctReadersReceiveOnlyTheirChatsWritesAndDeletes() {
        val chat = ResponseHighlightStore.forResponse(directory.root, 3, "12:x:y:1:doc")
        val favorite = ResponseHighlightStore.forResponse(directory.root, 3, "12:::1:")
        val signal = ResponseHighlightStore.changes(directory.root, 3)
        val other = ResponseHighlightStore.changes(directory.root, 4)
        val otherRoot = ResponseHighlightStore.changes(directory.newFolder(), 3)
        val marks = listOf(ResponseMark(page, 0, 3))
        assertEquals(0L, signal.value)
        chat.save(emptyList(), marks)
        assertEquals(1L, favorite.changes.value)
        assertEquals(marks, favorite.load())
        assertThrows(IllegalStateException::class.java) { favorite.save(emptyList(), marks) }
        assertEquals(1L, signal.value)
        favorite.save(marks, emptyList())
        assertEquals(2L, chat.changes.value)
        assertEquals(emptyList<ResponseMark>(), chat.load())
        ResponseHighlightStore.deleteChat(directory.root, 3)
        assertEquals(3L, signal.value)
        assertThrows(IllegalStateException::class.java) { chat.save(emptyList(), marks) }
        assertEquals(0L, other.value)
        assertEquals(0L, otherRoot.value)
    }

    @Test fun corruptFileCannotReplaceOrMigrateExistingInk() {
        val raw = "83:provider:run:1:"
        val marks = listOf(ResponseMark(page, 0, 3))
        ResponseHighlightStore(directory.root, 1, raw).save(emptyList(), marks)
        val file = directory.root.walk().single { it.isFile }
        val bytes = file.readBytes()
        bytes[bytes.lastIndex - Int.SIZE_BYTES] = 14
        file.writeBytes(bytes)
        val target = ResponseHighlightStore.forResponse(directory.root, 1, raw)
        assertThrows(IllegalArgumentException::class.java) { target.load() }
        assertThrows(IllegalArgumentException::class.java) { target.save(emptyList(), marks) }
        assertEquals(file, directory.root.walk().single { it.isFile })
    }
}
