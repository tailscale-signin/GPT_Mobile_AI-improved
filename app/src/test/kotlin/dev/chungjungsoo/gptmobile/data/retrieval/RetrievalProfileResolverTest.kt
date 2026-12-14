package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalProfileResolverTest {
    @Test fun distinctSelectorsCannotRepeatTheSameServingProfileAsFallback() {
        val gateway = profile("gateway")
        val cloud = profile("cloud")
        val primary = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY)
        for (fallback in listOf(RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT), RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, gateway.uid))) {
            val routes = RetrievalProfileResolver.routes(primary, fallback, gateway.uid, listOf(cloud, gateway), setOf(gateway.uid))
            assertEquals(listOf(gateway), routes.map { it.profile })
        }
    }

    @Test fun noFallbackPreservesAnUnavailableGatewayDespiteAnActiveCloudProfile() {
        val cloud = profile("cloud")
        val routes = RetrievalProfileResolver.routes(RetrievalProfileSelection(RetrievalProfileMode.GATEWAY), null, cloud.uid, listOf(cloud), emptySet())
        assertEquals(1, routes.size)
        assertEquals("PROFILE_UNAVAILABLE", routes.single().reason)
        assertNull(routes.single().profile)
    }

    @Test fun aSeparatelySelectedFallbackRetainsTheDefaultFailureAndItsOwnIdentity() {
        val fallback = profile("selected-fallback")
        val other = profile("active-cloud")
        val routes = RetrievalProfileResolver.routes(
            RetrievalProfileSelection(RetrievalProfileMode.GATEWAY),
            RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, fallback.uid),
            other.uid,
            listOf(other, fallback),
            emptySet()
        )
        assertEquals(listOf(null, fallback), routes.map { it.profile })
        assertEquals(listOf("PROFILE_UNAVAILABLE", "AVAILABLE"), routes.map { it.reason })
    }

    @Test
    fun savedIdentitySurvivesRenamingAndNeverDependsOnInventoryOrder() {
        val selected = profile("chosen").copy(name = "Renamed")
        val other = profile("other").copy(name = "Renamed")
        val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "chosen")
        for (profiles in listOf(listOf(selected, other), listOf(other, selected))) {
            val result = RetrievalProfileResolver.resolve(selection, "other", profiles, setOf("other"))
            assertTrue(result.available)
            assertEquals(selected, result.profile)
        }
    }

    @Test
    fun missingAndEmptySavedIdentitiesNeverFallBackToActiveOrVerifiedGateway() {
        val profiles = listOf(profile("active"), profile("gateway"), profile(""))
        for (uid in listOf(null, "", "removed")) {
            val result = RetrievalProfileResolver.resolve(RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, uid), "active", profiles, setOf("gateway"))
            assertNull(result.profile)
            assertEquals("PROFILE_UNAVAILABLE", result.reason)
        }
    }

    @Test
    fun duplicateSavedOrActiveIdentitiesAreAmbiguousEvenWhenOneIsDisabled() {
        val profiles = listOf(profile("chosen"), profile("chosen", enabled = false), profile("replacement"))
        for (selection in listOf(RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "chosen"), RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT))) {
            val result = RetrievalProfileResolver.resolve(selection, "chosen", profiles, setOf("replacement"))
            assertNull(result.profile)
            assertEquals("PROFILE_AMBIGUOUS", result.reason)
        }
    }

    @Test
    fun disabledAndUnconfiguredSavedProfilesRemainUnavailableWithoutReplacement() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "chosen")
        val disabled = RetrievalProfileResolver.resolve(selection, "other", listOf(profile("chosen", enabled = false), profile("other")), setOf("other"))
        assertEquals("PROFILE_DISABLED", disabled.reason)
        assertFalse(disabled.available)
        val noModel = RetrievalProfileResolver.resolve(selection, "other", listOf(profile("chosen").copy(model = "  "), profile("other")), setOf("other"))
        assertEquals("MODEL_UNSELECTED", noModel.reason)
        assertFalse(noModel.available)
    }

    @Test
    fun activeSelectionCannotResolveThroughNameOrAnotherEnabledProfile() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.ACTIVE_CHAT)
        val result = RetrievalProfileResolver.resolve(selection, "removed", listOf(profile("replacement").copy(name = "removed")), setOf("replacement"))
        assertFalse(result.available)
        assertEquals("PROFILE_UNAVAILABLE", result.reason)
    }

    @Test
    fun gatewayRequiresVerifiedIdentityAndNeverFallsBackToActiveCloud() {
        val cloud = profile("cloud").copy(name = "Gateway")
        val selection = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY)
        val unavailable = RetrievalProfileResolver.resolve(selection, cloud.uid, listOf(cloud), emptySet())
        assertFalse(unavailable.available)
        assertEquals("PROFILE_UNAVAILABLE", unavailable.reason)
        val gateway = profile("verified")
        val available = RetrievalProfileResolver.resolve(selection, cloud.uid, listOf(cloud, gateway), setOf(gateway.uid))
        assertEquals(gateway, available.profile)
    }

    @Test
    fun activeVerifiedGatewayDisambiguatesOtherwiseAmbiguousGateways() {
        val profiles = listOf(profile("first"), profile("second"), profile("cloud"))
        val selection = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY)
        val verified = setOf("first", "second")
        val ambiguous = RetrievalProfileResolver.resolve(selection, "cloud", profiles, verified)
        assertEquals("PROFILE_AMBIGUOUS", ambiguous.reason)
        assertNull(ambiguous.profile)
        val active = RetrievalProfileResolver.resolve(selection, "second", profiles, verified)
        assertEquals("second", active.profile?.uid)
    }

    @Test
    fun duplicateAutomaticRouteIdentityCannotMakeAnotherRouteLookUnique() {
        for (mode in listOf(RetrievalProfileMode.GATEWAY, RetrievalProfileMode.DEVICE_LOCAL)) {
            val type = if (mode == RetrievalProfileMode.DEVICE_LOCAL) ClientType.LITERT_LM else ClientType.CUSTOM
            for (duplicateEnabled in listOf(true, false)) {
                val profiles = listOf(profile("duplicate", type), profile("duplicate", type, duplicateEnabled), profile("other", type))
                val selection = RetrievalProfileSelection(mode)
                for (active in listOf("duplicate", "outside")) {
                    val result = RetrievalProfileResolver.resolve(selection, active, profiles, setOf("duplicate", "other"))
                    assertNull(result.profile)
                    assertEquals("PROFILE_AMBIGUOUS", result.reason)
                }
            }
        }
    }

    @Test
    fun deviceLocalDoesNotSelectNetworkRuntimesAndUsesActiveLocalTie() {
        val selection = RetrievalProfileSelection(RetrievalProfileMode.DEVICE_LOCAL)
        val remote = listOf(profile("ollama", ClientType.OLLAMA), profile("cloud"), profile("disabled", ClientType.LITERT_LM, false))
        assertEquals("PROFILE_UNAVAILABLE", RetrievalProfileResolver.resolve(selection, "ollama", remote, setOf("ollama")).reason)
        val local = remote + listOf(profile("local-a", ClientType.LITERT_LM), profile("local-b", ClientType.LITERT_LM))
        assertEquals("PROFILE_AMBIGUOUS", RetrievalProfileResolver.resolve(selection, "cloud", local, emptySet()).reason)
        assertEquals("local-b", RetrievalProfileResolver.resolve(selection, "local-b", local, emptySet()).profile?.uid)
    }

    private fun profile(uid: String, type: ClientType = ClientType.CUSTOM, enabled: Boolean = true): PlatformV2 =
        PlatformV2(uid = uid, name = "Research", compatibleType = type, enabled = enabled, model = "selected-model")
}
