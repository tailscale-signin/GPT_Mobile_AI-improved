package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class EffectiveProfileSelectionTest {
    private val first = PlatformV2(uid = "first", name = "First", model = "saved-first", enabled = true)
    private val second = PlatformV2(uid = "second", name = "Second", model = "saved-second", enabled = true)
    private val third = PlatformV2(uid = "third", name = "Third", model = "saved-third", enabled = true)
    private val profiles = listOf(first, second, third)
    private val active = listOf("first", "second", "third")

    @Test fun oneMessageSelectionControlsBothTheSummaryAndSettingsTarget() {
        val selected = resolveComposerConfiguredProfiles(profiles, active, emptySet(), mapOf("second" to " chat-second "), nextMessageProfileUid = "second")
        assertEquals(listOf("second"), selected.map { it.uid })
        assertEquals("chat-second", selected.single().model)
        assertEquals("second", selected.first().uid)
    }

    @Test fun unavailableOneMessageSelectionDoesNotFallBackToAnotherProfile() {
        for (uid in listOf("missing", "second")) {
            val selected = resolveComposerConfiguredProfiles(profiles, active, setOf("second"), emptyMap(), nextMessageProfileUid = uid)
            assertEquals(emptyList<PlatformV2>(), selected)
        }
        assertEquals(emptyList<PlatformV2>(), resolveComposerConfiguredProfiles(listOf(first, second.copy(enabled = false)), active, emptySet(), emptyMap(), nextMessageProfileUid = "second"))
    }

    @Test fun ordinaryRosterKeepsSelectionOrderAndExcludesPausedOrDisabledProfiles() {
        val selected = resolveComposerConfiguredProfiles(listOf(first, second.copy(enabled = false), third), listOf("third", "second", "first"), setOf("third"), emptyMap())
        assertEquals(listOf(first), selected)
    }

    @Test fun combinedRosterAndFrozenModelsTakePrecedenceOverCurrentConversationDefaults() {
        val selected = resolveComposerConfiguredProfiles(
            profiles,
            active,
            setOf("third"),
            mapOf("first" to "chat-first", "third" to "new-chat-third"),
            combinedProfileUids = listOf("third", "first"),
            combinedModels = mapOf("third" to "accepted-third", "first" to "accepted-first")
        )
        assertEquals(listOf("third", "first"), selected.map { it.uid })
        assertEquals(listOf("accepted-third", "accepted-first"), selected.map { it.model })
    }

    @Test fun primaryOnlyCombinedSelectionAndAnEmptyAcceptedRosterStayExact() {
        val primary = resolveComposerConfiguredProfiles(profiles, active, emptySet(), emptyMap(), combinedProfileUids = listOf("third"), combinedModels = mapOf("third" to "accepted-primary"))
        assertEquals(listOf("third"), primary.map { it.uid })
        assertEquals("accepted-primary", primary.single().model)
        assertEquals(emptyList<PlatformV2>(), resolveComposerConfiguredProfiles(profiles, active, emptySet(), emptyMap(), nextMessageProfileUid = "second", combinedProfileUids = listOf("third")))
        assertEquals(emptyList<PlatformV2>(), resolveComposerConfiguredProfiles(profiles, active, emptySet(), emptyMap(), combinedProfileUids = emptyList()))
    }

    @Test fun previewAndSendShareBlankFallbackAndTrimmedModelResolution() {
        for (override in listOf("", " ", "\n\t")) {
            assertSame(first, resolvePlatformModel(first, mapOf(first.uid to override)))
            assertSame(first, resolveComposerConfiguredProfiles(profiles, listOf(first.uid), emptySet(), mapOf(first.uid to override)).single())
        }
        assertEquals("trimmed-model", resolvePlatformModel(first, mapOf(first.uid to "  trimmed-model\n")).model)
        assertEquals("saved-first", first.model)
    }
}
