package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.NewChatType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupChatSelectionTest {
    private val profiles = listOf("one", "two", "three")
    private val modes = NewChatType.entries.toSet()

    @Test fun freshChatUsesSingleAndTheExactLastProfile() {
        val restored = StartupChatSelectionPolicy.restore(profiles, listOf("two", "three"), null, null)
        assertEquals(NewChatType.SINGLE, restored.mode)
        assertEquals(listOf("two"), restored.profileUids)
        assertTrue(restored.ready)
    }

    @Test fun deletedLastProfileNeverFallsThroughToAnotherProvider() {
        val restored = StartupChatSelectionPolicy.restore(profiles, listOf("deleted", "two"), null, null)
        assertEquals(listOf("deleted"), restored.profileUids)
        assertNotNull(StartupChatSelectionPolicy.blocker(restored, profiles.toSet(), modes, false))
    }

    @Test fun firstInstallationSelectsOneAvailableProfileOrKeepsAnEmptySelection() {
        assertEquals(listOf("one"), StartupChatSelectionPolicy.restore(profiles, emptyList(), null, null).profileUids)
        assertTrue(StartupChatSelectionPolicy.restore(emptyList(), emptyList(), null, null).profileUids.isEmpty())
    }

    @Test fun recreatedMultiSelectionPreservesExplicitModeAndProfileOrder() {
        val restored = StartupChatSelectionPolicy.restore(profiles, listOf("three"), NewChatType.MULTI_CHAT.name, listOf("two", "one", "two"))
        assertEquals(NewChatType.MULTI_CHAT, restored.mode)
        assertEquals(listOf("two", "one"), restored.profileUids)
    }

    @Test fun recreatedEmptyMultiSelectionDoesNotRestoreAProfileTheUserRemoved() {
        val restored = StartupChatSelectionPolicy.restore(profiles, listOf("one"), NewChatType.MULTI_CHAT.name, emptyList())
        assertTrue(restored.profileUids.isEmpty())
        assertNotNull(StartupChatSelectionPolicy.blocker(restored, profiles.toSet(), modes, false))
    }

    @Test fun singleAndGitHubRetainOnlyOneSelectedProfile() {
        val multi = StartupChatSelection(NewChatType.MULTI_CHAT, profiles, ready = true)
        listOf(NewChatType.SINGLE, NewChatType.GITHUB).forEach { mode ->
            assertEquals(listOf("one"), StartupChatSelectionPolicy.chooseMode(multi, mode).profileUids)
        }
        val single = StartupChatSelectionPolicy.chooseMode(multi, NewChatType.SINGLE)
        assertEquals(listOf("two"), StartupChatSelectionPolicy.chooseProfile(single, "two").profileUids)
        assertEquals(listOf("one"), StartupChatSelectionPolicy.chooseProfile(single, "one").profileUids)
    }

    @Test fun multiAndCombinedRequireTwoExplicitParticipants() {
        listOf(NewChatType.MULTI_CHAT, NewChatType.COMBINED).forEach { mode ->
            val one = StartupChatSelection(mode, listOf("one"), ready = true)
            assertNotNull(StartupChatSelectionPolicy.blocker(one, profiles.toSet(), modes, false))
            val two = StartupChatSelectionPolicy.chooseProfile(one, "two")
            assertNull(StartupChatSelectionPolicy.blocker(two, profiles.toSet(), modes, false))
            assertEquals(one, StartupChatSelectionPolicy.chooseProfile(two, "two"))
        }
    }

    @Test fun researchAllowsOneProfileButRemovedPluginStillBlocks() {
        val research = StartupChatSelection(NewChatType.RESEARCH, listOf("one"), ready = true)
        assertNull(StartupChatSelectionPolicy.blocker(research, profiles.toSet(), modes, false))
        assertNotNull(StartupChatSelectionPolicy.blocker(research, profiles.toSet(), modes - NewChatType.RESEARCH, false))
    }

    @Test fun gitHubNeedsAnExplicitWorkspaceAndCurrentProfile() {
        val github = StartupChatSelection(NewChatType.GITHUB, listOf("one"), ready = true)
        assertNotNull(StartupChatSelectionPolicy.blocker(github, profiles.toSet(), modes, false))
        assertNull(StartupChatSelectionPolicy.blocker(github, profiles.toSet(), modes, true))
        assertNotNull(StartupChatSelectionPolicy.blocker(github, emptySet(), modes, true))
    }

    @Test fun removingUnavailableParticipantsIsExplicitAndKeepsOrderWithoutSubstitution() {
        val selection = StartupChatSelection(NewChatType.COMBINED, listOf("removed", "three", "two"), ready = true)
        assertNotNull(StartupChatSelectionPolicy.blocker(selection, profiles.toSet(), modes, false))
        val repaired = StartupChatSelectionPolicy.removeUnavailable(selection, profiles.toSet())
        assertEquals(listOf("three", "two"), repaired.profileUids)
        assertNull(StartupChatSelectionPolicy.blocker(repaired, profiles.toSet(), modes, false))
        val empty = StartupChatSelectionPolicy.removeUnavailable(selection, setOf("one"))
        assertTrue(empty.profileUids.isEmpty())
        assertNotNull(StartupChatSelectionPolicy.blocker(empty, profiles.toSet(), modes, false))
    }

    @Test fun researchChecksEverySelectedProfileAndOtherModesIgnoreResearchSettings() {
        val selection = StartupChatSelection(NewChatType.RESEARCH, profiles, ready = true)
        val checked = mutableListOf<String>()
        val reason = StartupChatSelectionPolicy.blocker(selection, profiles.toSet(), modes, false) { uid ->
            checked += uid
            "Network tools disabled".takeIf { uid == "two" }
        }
        assertEquals("Network tools disabled", reason)
        assertEquals(listOf("one", "two"), checked)
        assertNull(StartupChatSelectionPolicy.blocker(selection, profiles.toSet(), modes, false) { null })
        val multi = StartupChatSelectionPolicy.chooseMode(selection, NewChatType.MULTI_CHAT)
        assertNull(StartupChatSelectionPolicy.blocker(multi, profiles.toSet(), modes, false) { error("Unexpected Research check") })
        assertNotNull(StartupChatSelectionPolicy.blocker(selection, emptySet(), modes, false) { error("Unknown profile") })
    }

    @Test fun preparingOrAcceptedTurnsFreezeSelectionWhileRejectedTurnsRemainEditable() {
        assertTrue(StartupChatSelectionPolicy.canEdit(true, false, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(false, false, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, true, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, true, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, false, true, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, false, false, true))
    }

    @Test fun privateShortcutOnlyAppliesToFreshDraftsAndNeverUnlocksAnExistingRoom() {
        fun selection(default: Boolean, saved: Boolean?, locked: Boolean?) =
            StartupChatSelectionPolicy.restore(profiles, listOf("one"), null, null, default, saved, locked)
        assertFalse(StartupChatSelectionPolicy.restore(profiles, listOf("one"), null, null).privacySelected)
        assertTrue(selection(true, null, null).privacySelected)
        assertFalse(selection(false, null, null).privacySelected)
        assertFalse(selection(true, false, null).privacySelected)
        assertFalse(selection(true, null, false).privacySelected)
        assertTrue(selection(false, false, true).privacySelected)
        assertTrue(selection(false, true, false).privacySelected)
    }

    @Test fun switchingModesAndParticipantsPreservesThePrivateChoiceUntilExplicitlyCleared() {
        val fresh = StartupChatSelectionPolicy.restore(profiles, listOf("one"), null, null)
        val privateChat = StartupChatSelectionPolicy.choosePrivacy(fresh, true, savedLock = false)
        val multi = StartupChatSelectionPolicy.chooseMode(privateChat, NewChatType.MULTI_CHAT)
        val two = StartupChatSelectionPolicy.chooseProfile(multi, "two")
        assertTrue(two.privacySelected)
        assertNull(StartupChatSelectionPolicy.blocker(two, profiles.toSet(), modes, false))
        assertTrue(StartupChatSelectionPolicy.choosePrivacy(two, false, savedLock = true).privacySelected)
        assertFalse(StartupChatSelectionPolicy.choosePrivacy(two, false, savedLock = false).privacySelected)
    }

    @Test fun privateTextCanSubmitWithoutAnyProviderRetentionEvidence() {
        for (mode in listOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED)) {
            val selected = if (mode == NewChatType.SINGLE) listOf("one") else profiles
            val draft = StartupChatSelection(mode, selected, ready = true, privacySelected = true)
            val blocker = StartupChatSelectionPolicy.blocker(draft, profiles.toSet(), modes, false)
            assertTrue(StartupChatSelectionPolicy.canSubmit(draft, blocker))
            assertFalse(StartupChatSelectionPolicy.canSubmit(draft.copy(updating = true), blocker))
            assertFalse(StartupChatSelectionPolicy.canSubmit(draft.copy(ready = false), blocker))
            assertFalse(StartupChatSelectionPolicy.canSubmit(draft, "Local masking unavailable"))
        }
    }

    @Test fun privateModeBlocksUnsupportedWorkflowsBeforeAnyToolOrRepositoryChecks() {
        for (mode in listOf(NewChatType.GITHUB, NewChatType.RESEARCH)) {
            val selection = StartupChatSelection(mode, listOf("one"), ready = true, privacySelected = true)
            val reason = StartupChatSelectionPolicy.blocker(selection, profiles.toSet(), modes, true) { error("No tool access") }
            assertEquals("Privacy Mode is only available in Single, Multi and Combined chats. Turn it off to continue.", reason)
        }
    }

    @Test fun onlySingleMultiAndCombinedChatsCanTurnPrivacyOn() {
        val covered = setOf(NewChatType.SINGLE, NewChatType.MULTI_CHAT, NewChatType.COMBINED)
        for (mode in NewChatType.entries) {
            val open = StartupChatSelection(mode, profiles, ready = true)
            assertEquals(mode.name, mode in covered, StartupChatSelectionPolicy.canTogglePrivacy(open))
            assertEquals(mode.name, mode in covered, StartupChatSelectionPolicy.choosePrivacy(open, true, savedLock = false).privacySelected)
            // Switching type keeps protection on until the user clears it. A saved lock cannot be cleared.
            val carried = open.copy(privacySelected = true)
            assertTrue(StartupChatSelectionPolicy.canTogglePrivacy(carried))
            assertFalse(StartupChatSelectionPolicy.choosePrivacy(carried, false, savedLock = false).privacySelected)
            assertTrue(StartupChatSelectionPolicy.choosePrivacy(carried, false, savedLock = true).privacySelected)
        }
    }
}
