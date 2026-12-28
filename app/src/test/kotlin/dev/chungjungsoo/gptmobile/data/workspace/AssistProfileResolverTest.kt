package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

    @Test fun directInferenceServersStaySelectableWithoutGatewayProbesAtEveryLevel() {
        for (type in listOf(ClientType.OLLAMA, ClientType.LLAMA)) {
            val direct = a.copy(compatibleType = type, apiUrl = "http://192.168.1.10:11434")
            val profiles = listOf(b, direct)
            assertNull(AssistProfileResolver.gatewayProbeKey(direct, profiles, settings))
            for (level in IntelligenceEffort.entries) {
                val selected = AssistProfileResolver.select(AssistPreferences(intelligence = level), direct)
                assertEquals(direct, AssistProfileResolver.resolve(profiles, selected, settings))
                assertEquals(level, selected.intelligence)
                assertFalse(AssistProfileResolver.permitsMemory(direct, selected, settings))
            }
        }
    }

    @Test fun onlyExactGatewayRoutesGetModelSpecificAvailabilityWithoutChangingOwnership() {
        for (type in listOf(ClientType.OPENAI, ClientType.CUSTOM, ClientType.LLAMA, ClientType.OLLAMA)) {
            val profile = a.copy(compatibleType = type, apiUrl = "http://192.168.1.10:8090/v1")
            val key = gatewayExclusiveConnectionKey(profile.uid, profile.apiUrl)
            val verified = settings.copy(gatewayVerifiedConnections = mapOf(key to "verified"))
            val exclusive = settings.copy(gatewayExclusiveConnections = setOf(key))
            for (config in listOf(verified, exclusive)) {
                fun probe(item: PlatformV2) = AssistProfileResolver.gatewayProbeKey(item, listOf(item, b), config)
                val current = requireNotNull(probe(profile))
                assertEquals(current, probe(profile.copy(name = "Renamed")))
                assertFalse(current == requireNotNull(probe(profile.copy(model = "changed"))))
                assertNull(probe(profile.copy(apiUrl = "http://192.168.1.11:8090/v1")))
                assertNull(probe(profile.copy(enabled = false)))
                assertNull(probe(profile.copy(batchMode = true)))
                assertNull(AssistProfileResolver.gatewayProbeKey(profile, listOf(profile, profile), config))
                val chosen = AssistProfileResolver.select(AssistPreferences(), profile)
                assertFalse(AssistProfileResolver.permitsMemory(profile, chosen.copy(cloudMemory = true), config))
                assertTrue(AssistProfileResolver.permitsMemory(profile, chosen.copy(gatewayMemory = true), config))
            }
            assertTrue(verified.gatewayExclusiveConnections.isEmpty())
        }
    }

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
    fun deliveredCardsAndScheduledTasksKeepTheirOwnModelAcrossRestartAndSelectionChanges() {
        val chosen = AssistProfileResolver.select(pinned, b)
        val original = AssistHighlight("card", "topic", "Update", "A public story.", "Site", "https://example.org", 1L, 2L, "Topic")
            .prepareForDelivery(a.uid, pinned.profileRevision)
        val delivered = Json.decodeFromString<AssistHighlight>(Json.encodeToString(original)).prepareForDelivery(b.uid, chosen.profileRevision)
        val selection = AssistProfileResolver.replySelection(delivered, chosen)
        assertEquals(a, AssistProfileResolver.resolve(listOf(b, a), selection, settings))
        val scheduled = AssistTask(a.uid, 1L, search = true, profileRevision = pinned.profileRevision)
        val task = Json.decodeFromString<AssistTask>(Json.encodeToString(scheduled))
        assertEquals(a, AssistProfileResolver.taskProfile(listOf(a, b), task.profile, task.profileRevision))
        for (changed in listOf(a.copy(model = "changed"), a.copy(apiUrl = "https://new.example"), a.copy(providerConnectionUid = "other"))) {
            assertNull(AssistProfileResolver.resolve(listOf(b, changed), selection, settings))
            assertNull(AssistProfileResolver.taskProfile(listOf(b, changed), task.profile, task.profileRevision))
        }
        assertNull(AssistProfileResolver.taskProfile(listOf(a, a), task.profile, task.profileRevision))
        val legacy = Json.decodeFromString<AssistTask>("""{"profile":"a","due":1}""")
        assertEquals(a, AssistProfileResolver.taskProfile(listOf(a, b), legacy.profile, legacy.profileRevision))
        assertEquals(pinned, AssistProfileResolver.replySelection(delivered.copy(replyRevision = ""), pinned))
    }

    @Test
    fun switchingToAnUnselectedLocalProfileDoesNotBypassTheChosenRoute() {
        val phone = a.copy(compatibleType = ClientType.LITERT_LM)
        assertFalse(AssistProfileResolver.permitsMemory(phone, consent, settings))
        val selected = AssistProfileResolver.select(consent, phone)
        assertTrue(AssistProfileResolver.permitsMemory(phone, selected, settings))
        assertFalse(AssistProfileResolver.permitsMemory(phone.copy(model = "changed"), selected, settings))
        assertFalse(AssistProfileResolver.permitsMemory(phone.copy(batchMode = true), selected, settings))
    }

    @Test fun automaticSearchUsesTheFirstEligibleProfile() {
        val restricted = a.copy(disableRemoteTools = true)
        val search = settings.withToolPluginEnabled(ToolPluginId.WEB_SEARCH, true)
            .withProfileToolPluginEnabled(b.uid, ToolPluginId.WEB_SEARCH, true)
        val profiles = listOf(restricted, b)
        assertEquals(b, AssistProfileResolver.resolve(profiles, AssistPreferences(), search, search = true))
        assertEquals(restricted, AssistProfileResolver.resolve(profiles, AssistPreferences(), search))
        assertNull(AssistProfileResolver.resolve(profiles, pinned, search, search = true))
        assertNull(AssistProfileResolver.resolve(profiles, AssistPreferences(), search.copy(backgroundGeneration = false), search = true))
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

    @Test fun aConfirmationCannotMoveToAnotherProfileOrReinstateRevokedAccess() {
        val automatic = AssistPreferences()
        fun valid(
            shown: AssistPreferences = automatic,
            current: AssistPreferences = shown,
            profiles: List<PlatformV2> = listOf(a, b),
            destination: AssistDestination = AssistDestination.REMOTE
        ) = AssistProfileResolver.reviewStillCurrent(a, shown, current, profiles, settings, destination, briefing = false)
        assertTrue(valid())
        assertTrue(valid(current = automatic.copy(compact = true)))
        assertFalse(valid(profiles = listOf(b, a)))
        assertFalse(valid(profiles = listOf(a.copy(model = "different"))))
        assertFalse(valid(profiles = listOf(a.copy(apiUrl = "https://other.example"))))
        assertFalse(valid(destination = AssistDestination.GATEWAY))
        assertFalse(valid(shown = consent, current = pinned))
        assertFalse(valid(shown = pinned, current = AssistProfileResolver.select(pinned, b)))
        assertFalse(AssistProfileResolver.reviewStillCurrent(a, pinned, pinned.copy(publicChecks = false), listOf(a), settings, AssistDestination.REMOTE, briefing = true))
    }
}
