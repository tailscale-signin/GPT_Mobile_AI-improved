package dev.chungjungsoo.gptmobile.presentation.ui.home

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.model.FavoriteFolders
import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatViewModel
import dev.chungjungsoo.gptmobile.presentation.ui.chat.withSavedFavorite
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteFoldersTest {
    private val saved = MessageV2(chatId = 9, id = 13, platformType = "one", content = "Full reply", isFavorite = true)

    @Test fun newFolderReceivesTheSelectedReplyAndSurvivesRenameAndReopen() {
        val folders = FavoriteFolders.fromStored(listOf("Old", "__selected_favorite_group__:Old"), mapOf(1 to "Old"))
        assertEquals("Old", folders.selected)
        val created = folders.create("  Recipes ", saved.id)
        assertEquals("Recipes", created.selected)
        assertEquals("Recipes", created.assignments[saved.id])
        val renamed = created.rename("Recipes", "Meals")
        val reopened = FavoriteFolders.fromStored(renamed.storedGroups(), renamed.assignments)
        assertEquals(renamed, reopened)
        assertEquals("Meals", reopened.selected)
        assertEquals(mapOf(1 to "Old", saved.id to "Meals"), reopened.assignments)
        val removed = reopened.remove("Meals")
        assertEquals(FavoriteFolders.ALL, removed.selected)
        assertEquals(mapOf(1 to "Old"), removed.assignments)
        assertEquals(listOf("All"), FavoriteFolders.fromStored(removed.remove("Old").storedGroups()).names)
    }

    @Test fun rejectsReservedNamesAndStaleAssignments() {
        val folders = FavoriteFolders()
        listOf("  ", "aLL", "Work ", "__favorite_groups_initialized__", "__selected_favorite_group__:X").forEach {
            assertThrows(IllegalArgumentException::class.java) { folders.create(it) }
        }
        assertThrows(IllegalArgumentException::class.java) { folders.assign(1, "All") }
        assertThrows(IllegalArgumentException::class.java) { folders.remove("Work").assign(1, "Work") }
        assertThrows(IllegalArgumentException::class.java) { folders.remove("All") }
        assertEquals("All", FavoriteFolders.fromStored(listOf("__selected_favorite_group__:Removed")).selected)
    }

    @Test fun copyAndOpenRequireTheSameStoredStarEvenWhenCompletionReturnsALaterAnswer() {
        val request = saved.copy(content = "Snippet")
        assertTrue(saved.matchesFavorite(request))
        assertFalse(saved.copy(id = 15).matchesFavorite(request))
        assertFalse(saved.copy(chatId = 1).matchesFavorite(request))
        assertFalse(saved.copy(platformType = "different").matchesFavorite(request))
        assertFalse(saved.copy(isFavorite = false).matchesFavorite(request))
    }

    @Test fun storingAStarAfterPagingTargetsOnlyTheOriginalReply() {
        val other = saved.copy(id = 11, platformType = "two", isFavorite = false)
        val paged = ChatViewModel.GroupedMessages(assistantMessages = listOf(listOf(other), listOf(other.copy(id = 12), saved)))
        val unstarred = paged.withSavedFavorite(saved.chatId, saved.id, false)
        assertEquals(saved.copy(isFavorite = false), unstarred.assistantMessages[1][1])
        assertEquals(paged, unstarred.withSavedFavorite(saved.chatId, saved.id, true))
        assertSame(paged, paged.withSavedFavorite(1, saved.id, false))
        assertSame(paged, paged.withSavedFavorite(saved.chatId, 0, true))
    }
}
