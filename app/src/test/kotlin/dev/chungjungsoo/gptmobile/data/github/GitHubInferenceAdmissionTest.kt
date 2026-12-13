package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.github.GitHubInferenceAdmission.Destination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubInferenceAdmissionTest {
    private fun allowed(route: Destination, local: Boolean = false, cloud: Boolean = false, enabled: Boolean = true, current: Boolean = true, role: Boolean = true) =
        GitHubInferenceAdmission.allows(route, local, cloud, enabled, current, role)

    @Test fun onlyExplicitCloudPermissionAdmitsAnExternalHelper() {
        assertTrue(allowed(Destination.DEVICE))
        assertTrue(allowed(Destination.PRIVATE_SERVER))
        assertFalse(allowed(Destination.EXTERNAL))
        assertTrue(allowed(Destination.EXTERNAL, cloud = true))
    }

    @Test fun localMemoryAddedAfterSelectionStopsEveryOffDeviceDestination() {
        for (route in Destination.entries) {
            assertTrue(allowed(route, cloud = true))
            assertEquals(route == Destination.DEVICE, allowed(route, cloud = true, local = true))
        }
    }

    @Test fun changedProfileDisabledDelegationOrMissingRoleStopsEveryRoute() {
        for (route in Destination.entries) {
            assertFalse(allowed(route, cloud = true, current = false))
            assertFalse(allowed(route, cloud = true, enabled = false))
            assertFalse(allowed(route, cloud = true, role = false))
        }
    }

    private fun recovery(read: Boolean, enabled: Boolean = true, device: Boolean = true, advice: String? = "a", grant: String? = null, profile: String = "p1"): Boolean =
        GitHubInferenceAdmission.permitsRecovery(read, enabled, device, advice, grant, profile) { execution ->
            if (execution) mapOf("r" to "p1") else mapOf("a" to "p1")
        }

    @Test fun adviceRequiresLiveOnDeviceConsentAndNoReadSelection() {
        assertTrue(recovery(false, enabled = false))
        assertFalse(recovery(false, device = false))
        assertFalse(recovery(false, advice = null))
        assertFalse(recovery(false, advice = "r"))
        assertFalse(recovery(false, grant = "r"))
        assertFalse(recovery(false, profile = "p2"))
    }

    @Test fun readSelectionCannotBorrowAdviceConsentOrFallBackToIt() {
        assertTrue(recovery(true, grant = "r", device = false))
        assertFalse(recovery(true, grant = "r", enabled = false))
        assertFalse(recovery(true))
        assertFalse(recovery(true, grant = "a"))
        assertFalse(recovery(true, grant = "r", profile = "p2"))
    }

    @Test fun revokedAndEmptyGrantsStopBeforeResolvingCandidates() {
        for (grant in listOf(null, "", " ")) {
            assertFalse(GitHubInferenceAdmission.permitsRecovery(false, true, true, grant, null, "p1") { error("candidate lookup") })
            assertFalse(GitHubInferenceAdmission.permitsRecovery(true, true, true, "a", grant, "p1") { error("candidate lookup") })
        }
    }
}
