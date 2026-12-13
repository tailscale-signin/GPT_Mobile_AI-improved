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

    @Test fun preparingOrAcceptedTurnsFreezeSelectionWhileRejectedTurnsRemainEditable() {
        assertTrue(StartupChatSelectionPolicy.canEdit(true, false, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(false, false, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, true, false, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, true, false, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, false, true, false))
        assertFalse(StartupChatSelectionPolicy.canEdit(true, false, false, false, true))
    }
}
