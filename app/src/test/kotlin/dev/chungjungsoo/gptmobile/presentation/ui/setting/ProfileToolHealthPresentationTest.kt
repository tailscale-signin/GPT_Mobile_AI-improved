package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogConnectionDiscovery
import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventory
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryKey
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventorySource
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryStatus
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolEntry
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolHealth
import dev.chungjungsoo.gptmobile.data.github.GitHubChatProfileOverride
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileToolHealthPresentationTest {
    private val entry = ProfileToolEntry("read", "read", "Read a file", "repository", JsonObject(emptyMap()), permission = "READ", assigned = true)
    private val source = ProfileInventorySource(ProfileInventoryKey("profile", "mcp/source", "authority"), "Source", null, setOf("read"), GitHubChatProfileOverride.newProfile)
    private val available = ProfileInventoryStatus(source, ProfileInventory(listOf(entry), 1_000), emptyMap(), false)

    @Test fun anUntestedInventoryIsOnlyDescribedAsAnInventory() {
        val status = ProfileToolHealthPresentation.source(available, 2_000)
        assertEquals("Inventory available", status.title)
        assertTrue(status.detail.contains("execution is shown separately"))
        assertEquals("Inventory not loaded", ProfileToolHealthPresentation.source(available.copy(snapshot = null), 2_000).title)
    }

    @Test fun authenticationAndConfigurationNeedSettingsRatherThanRepeatedRefresh() {
        listOf(ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED, ToolCatalogDiscoveryState.CONFIGURATION_REQUIRED).forEach { state ->
            val blocked = available.copy(blocked = true, discovery = ToolCatalogConnectionDiscovery("source", state, "revision"))
            val status = ProfileToolHealthPresentation.source(blocked, 2_000)
            assertFalse(status.refreshAvailable)
            assertTrue(status.detail.contains("connection settings"))
        }
    }

    @Test fun oneFailedContractDoesNotLoseItsSuccessHistoryAfterRecovery() {
        val failed = ProfileToolHealth.observe(null, "TIMEOUT", 1_100)
        val status = available.copy(health = mapOf(entry.fingerprint to failed))
        assertEquals("Some tools need attention", ProfileToolHealthPresentation.source(status, 2_000).title)
        val recovered = status.copy(health = mapOf(entry.fingerprint to ProfileToolHealth.observe(failed, null, 1_200)))
        assertEquals("Inventory available", ProfileToolHealthPresentation.source(recovered, 2_000).title)
        assertEquals(1_100L, recovered.health[entry.fingerprint]?.lastFailureAt)
    }

    @Test fun anOldContractFailureDoesNotDeclareANewContractBroken() {
        val status = available.copy(health = mapOf("old-contract" to ProfileToolHealth.observe(null, "TIMEOUT", 1_100)))
        assertEquals("Inventory available", ProfileToolHealthPresentation.source(status, 2_000).title)
    }

    @Test fun knownRetryWaitCannotBeBypassedByTheRepairButton() {
        val source = available.copy(discovery = ToolCatalogConnectionDiscovery("source", ToolCatalogDiscoveryState.RECOVERY_BACKOFF, "revision", retryAtMillis = 10_000))
        assertFalse(ProfileToolHealthPresentation.source(source, 2_000).refreshAvailable)
        assertTrue(ProfileToolHealthPresentation.source(source, 11_000).refreshAvailable)
    }
}
