package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistProfileResolverTest {
    private val a = PlatformV2(uid = "a", name = "Same name", model = "original", apiUrl = "https://original.example")
    private val b = a.copy(uid = "b", model = "other")
    private val settings = AppFeatureSettings().withToolPluginEnabled(ToolPluginId.LOCAL_MEMORY, true)
        .withProfileToolPluginEnabled(a.uid, ToolPluginId.LOCAL_MEMORY, true)
    private val pinned = AssistProfileResolver.select(AssistPreferences(), a)
    private val consent = pinned.copy(
        cloudMemory = true,
        aiBriefingProfile = a.uid,
        aiBriefingModel = a.model,
        aiBriefingRoute = pinned.profileRevision
    )

    @Test
    fun pinnedModelNeverMovesOnRenameRemovalReorderOrEndpointChange() {
        assertEquals(a, AssistProfileResolver.resolve(listOf(b, a), pinned, settings))
        assertEquals("new", AssistProfileResolver.resolve(listOf(a.copy(name = "new")), pinned, settings)?.name)
        assertNull(AssistProfileResolver.resolve(listOf(b), pinned, settings))
        assertNull(AssistProfileResolver.resolve(listOf(a, a), pinned, settings))
        for (changed in listOf(a.copy(apiUrl = "https://other.example"), a.copy(model = "changed"), a.copy(enabled = false), a.copy(batchMode = true))) {
            assertNull(AssistProfileResolver.resolve(listOf(changed, b), pinned, settings))
        }
    }

    @Test
    fun repliesCanWorkWithSearchDisabledAndDoNotDelegateToAnotherProfile() {
        val restricted = a.copy(disableRemoteTools = true)
        assertEquals(restricted, AssistProfileResolver.resolve(listOf(restricted, b), pinned, settings))
        assertNull(AssistProfileResolver.resolve(listOf(restricted, b), pinned, settings, search = true))
        assertNull(AssistProfileResolver.resolve(listOf(a, b), pinned.copy(publicChecks = false), settings, search = true))
    }

    @Test
    fun firstExplicitGrantWorksAndChangingModelsInvalidatesBothGrants() {
        val accepted = AssistFeedState().withPreferences(consent).preferences
        assertEquals(a.uid, accepted.aiBriefingProfile)
        assertTrue(AssistProfileResolver.permitsMemory(a, accepted, settings))
        assertFalse(AssistProfileResolver.permitsMemory(a.copy(model = "different"), accepted, settings))
        assertFalse(AssistProfileResolver.permitsMemory(a, accepted, settings.withProfileToolPluginEnabled(a.uid, ToolPluginId.LOCAL_MEMORY, false)))
        val switched = AssistProfileResolver.select(accepted, b)
        assertFalse(switched.cloudMemory)
        assertFalse(switched.gatewayMemory)
        assertEquals("", switched.aiBriefingRoute)
        assertEquals("", switched.aiBriefingModel)
    }
}
