package dev.chungjungsoo.gptmobile.data.catalog

import dev.chungjungsoo.gptmobile.data.model.ToolServiceCatalog
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeMcpPresetsTest {
    @Test
    fun publicServicesRemainOptionalAndRequireNoCredentialsOrExtraRuntime() {
        assertEquals(16, freeMcpPresets.size)
        freeMcpPresets.forEach { preset ->
            assertTrue(preset.id, preset.isDirectlyInstallable)
            assertTrue(preset.id, preset.freeWithoutKey)
            assertTrue(preset.id, preset.verifiedRemote)
            assertEquals(MarketplaceGroup.PUBLIC, preset.browseGroup)
            assertEquals(MarketplaceSection.MCP, MarketplacePresentation.section(preset))
            assertEquals(McpTransportType.STREAMABLE_HTTP, preset.transportType)
            assertEquals("NONE", preset.suggestedAuthType)
            assertTrue(preset.headers.isEmpty() && preset.requiredFields.isEmpty())
            assertNull(preset.integratedTool)
            assertNull(preset.builtInPluginId)
            assertFalse(preset.isPreinstalled)
            assertTrue(preset.webSearchToolNames.isEmpty())
            assertTrue(preset.setupInstructions.isNotBlank() && preset.toolCapabilities.isNotEmpty())
        }
    }

    @Test
    fun theCompleteCatalogHasOneRegistrationForEachPublicEndpointAndAlias() {
        val all = GitHubMarketplaceCatalog.packages.map { it.preset } + McpPresetCatalog.presets
        freeMcpPresets.forEach { preset ->
            assertEquals(preset, McpPresetCatalog.findById(preset.id))
            assertEquals(preset, McpPresetCatalog.findByAlias(preset.alias))
            assertEquals(1, all.count { it.id == preset.id })
            assertEquals(1, all.count { it.alias.equals(preset.alias, ignoreCase = true) })
            assertTrue(preset.alias.matches(Regex("[a-z][a-z0-9_]{0,31}")))
            assertEquals(1, all.count { it.commandOrUrl.trimEnd('/') == preset.commandOrUrl.trimEnd('/') })
            listOf(preset.commandOrUrl, preset.websiteUrl).forEach {
                val uri = URI(it)
                assertEquals("https", uri.scheme)
                assertTrue(uri.host.isNotBlank() && uri.host.contains('.'))
                assertNull(uri.userInfo)
                assertNull(uri.query)
                assertNull(uri.fragment)
            }
        }
    }

    @Test
    fun categoryAndCapabilityFiltersFindSpecialistToolsWithoutPromotingThemToWebEngines() {
        val results = MarketplacePresentation.filterAndSort(
            GitHubMarketplaceCatalog.allPresets,
            MarketplaceSection.MCP,
            "climate normals",
            McpCategory.DATABASE,
            McpPricingType.FREE,
            MarketplaceSort.RECOMMENDED,
            emptySet()
        )
        assertEquals(listOf("meteostat"), results.map { it.id })
        freeMcpPresets.forEach { preset ->
            assertFalse(preset.id, ToolServiceCatalog.isSearchPreset(preset))
            assertFalse(preset.id, ToolServiceCatalog.isWebSource("service:${preset.id}"))
        }
    }
}
