package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalProfileChoicesTest {
    @Test
    fun identicallyNamedProfilesKeepDistinctSavedIdentitiesAndVisibleChoices() {
        val choices = retrievalProfileChoices(listOf(RetrievalProfileItem("shared-uid-first", "Research", "model", true), RetrievalProfileItem("shared-uid-second", "Research", "model", true)), false)
        val saved = choices.filter { it.selection?.mode == RetrievalProfileMode.SAVED_PROFILE }
        assertEquals(setOf("shared-uid-first", "shared-uid-second"), saved.map { it.selection?.profileUid }.toSet())
        assertNotEquals(saved[0].label, saved[1].label)
        assertTrue(saved.all { it.selectable })
    }

    @Test
    fun changingAProfileNameRetainsTheSavedUid() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "profile-uid")
        val before = retrievalProfileChoices(listOf(RetrievalProfileItem("profile-uid", "Old name", "model", true)), false)
        val after = retrievalProfileChoices(listOf(RetrievalProfileItem("profile-uid", "New name", "model", true)), false)
        assertEquals("Old name · model", retrievalProfileLabel(selection, before))
        assertEquals("New name · model", retrievalProfileLabel(selection, after))
        assertEquals(selection, after.single { it.selection == selection }.selection)
    }

    @Test
    fun removedSelectionsRemainUnavailableAndNeverBecomeGatewayOrActiveChat() {
        val selected = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "removed")
        val choices = retrievalProfileChoices(listOf(RetrievalProfileItem("replacement", "Other profile", "model", true)), true)
        assertEquals("Saved profile unavailable", retrievalProfileLabel(selected, choices))
        assertNotNull(retrievalProfileIssue(selected, choices))
        assertFalse(choices.any { it.selection == selected })
        assertEquals(RetrievalProfileMode.SAVED_PROFILE, selected.mode)
        assertEquals("removed", selected.profileUid)
    }

    @Test
    fun disabledAndAmbiguousSavedProfilesStayVisibleButCannotBeNewSelections() {
        val profiles = listOf(
            RetrievalProfileItem("disabled", "Disabled profile", "model", false),
            RetrievalProfileItem("duplicate", "First duplicate", "model", true),
            RetrievalProfileItem("duplicate", "Second duplicate", "model", true)
        )
        val choices = retrievalProfileChoices(profiles, false)
        for (uid in listOf("disabled", "duplicate")) {
            val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid)
            assertFalse(choices.single { it.selection == selection }.selectable)
            assertNotNull(retrievalProfileIssue(selection, choices))
        }
        assertEquals(1, choices.count { it.selection?.profileUid == "duplicate" })
    }

    @Test
    fun onlyFallbackMenuOffersNoneAndAvailableBindingsHaveNoIssue() {
        val profiles = listOf(RetrievalProfileItem("available", "Local worker", "model", true))
        assertFalse(retrievalProfileChoices(profiles, false).any { it.selection == null })
        val choices = retrievalProfileChoices(profiles, true)
        assertNull(choices.first().selection)
        assertEquals("None", choices.first().label)
        assertNull(retrievalProfileIssue(RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "available"), choices))
        assertNull(retrievalProfileIssue(RetrievalProfileSelection(), choices))
    }
}
