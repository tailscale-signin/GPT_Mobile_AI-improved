package dev.chungjungsoo.gptmobile.data.catalog

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketplaceBrowseTest {
    private val catalog = GitHubMarketplaceCatalog.allPresets

    private fun browse(section: MarketplaceSection, query: String = "", sort: MarketplaceSort = MarketplaceSort.RECOMMENDED) =
        MarketplacePresentation.filterAndSort(catalog, section, query, null, null, sort, emptySet())

    @Test
    fun builtInsExposeOptionalServicesWithoutInstallingAnMcpServer() {
        val first = marketplaceGroups(browse(MarketplaceSection.PLUGINS), MarketplaceSort.RECOMMENDED).first()
        assertEquals(MarketplaceGroup.INCLUDED.title, first.title)
        val services = first.items.take(2)
        assertEquals(listOf(ToolPluginId.HEALTH_CONNECT, ToolPluginId.AMAZON_ACCESS), services.map { it.builtInPluginId })
        services.forEach {
            assertTrue(it.isPreinstalled)
            assertTrue(it.freeWithoutKey)
            assertFalse(it.isDirectlyInstallable)
            assertFalse(AppFeatureSettings().isToolPluginEnabled(requireNotNull(it.builtInPluginId)))
            assertTrue(browse(MarketplaceSection.MCP).none { remote -> remote.id == it.id })
        }
    }

    @Test
    fun tripoIsAPaidOptInPluginAndNeverAnMcpServer() {
        val entry = browse(MarketplaceSection.PLUGINS, "tripo").single()
        assertEquals("builtin-tripo", entry.id)
        assertEquals(ToolPluginId.TRIPO, entry.builtInPluginId)
        assertEquals(McpPricingType.PAID, entry.pricing)
        assertTrue(entry.isPreinstalled)
        assertFalse(entry.isDirectlyInstallable)
        assertFalse(entry.freeWithoutKey)
        assertTrue(browse(MarketplaceSection.MCP, "tripo").isEmpty())
        val defaults = AppFeatureSettings()
        assertFalse(defaults.isToolPluginEnabled(ToolPluginId.TRIPO))
        val enabled = defaults.withToolPluginEnabled(ToolPluginId.TRIPO, true)
        assertTrue(enabled.isToolPluginEnabled(ToolPluginId.TRIPO))
        assertFalse(enabled.withToolPluginEnabled(ToolPluginId.TRIPO, false).isToolPluginEnabled(ToolPluginId.TRIPO))
    }

    @Test
    fun freeQuickFilterExcludesServersKeysTrialPlansAndGuides() {
        val free = catalog.filter { it.freeWithoutKey }
        val ids = free.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("builtin-amazon", "builtin-health-connect", "optional-polyhaven", "optional-ambientcg", "optional-canada-data")))
        assertTrue(ids.containsAll(freeMcpPresets.map { it.id }))
        listOf("jannafta-amazon", "serpapi-amazon", "bright-data-amazon", "optional-openstreetmap", "optional-yelp", "optional-geoapify", "optional-meetup", "deep-research").forEach {
            assertTrue(it, catalog.any { preset -> preset.id == it })
            assertFalse(it, it in ids)
        }
        free.forEach {
            assertTrue(it.requiredFields.isEmpty() && it.requiredEndpointQueryParameter == null)
            assertTrue(it.suggestedAuthType == "NONE" && it.commandOrUrl.isNotEmpty())
        }
    }

    @Test
    fun groupingNeverLosesOrRepeatsEntriesOrChangesChosenSort() {
        MarketplaceSection.entries.forEach { section ->
            MarketplaceSort.entries.forEach { sort ->
                val items = browse(section, sort = sort)
                val shown = marketplaceGroups(items, sort).flatMap { it.items }
                assertEquals(items.size, shown.size)
                assertEquals(items.toSet(), shown.toSet())
                if (sort != MarketplaceSort.RECOMMENDED) assertEquals(items, shown)
            }
        }
        assertTrue(marketplaceGroups(emptyList(), MarketplaceSort.RECOMMENDED).isEmpty())
    }

    @Test
    fun wordsCanMatchDifferentFieldsInAnyOrder() {
        assertEquals("builtin-health-connect", browse(MarketplaceSection.PLUGINS, "  sLeEP   smartwatch ").single().id)
        assertEquals("builtin-amazon", browse(MarketplaceSection.PLUGINS, "history ASIN").single().id)
        assertEquals("optional-polyhaven", browse(MarketplaceSection.PLUGINS, "3d textures").single().id)
        assertEquals(3, browse(MarketplaceSection.MCP, "Amazon").count { it.iconName == "amazon" })
        assertTrue(browse(MarketplaceSection.MCP, "smartwatch ASIN").isEmpty())
    }
}
