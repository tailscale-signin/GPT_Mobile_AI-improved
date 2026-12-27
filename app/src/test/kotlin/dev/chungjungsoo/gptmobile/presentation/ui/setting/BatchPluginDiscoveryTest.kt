package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchPluginDiscoveryTest {
    @Test
    fun batchIsAnOptInAccountActionAndNotAnAgentTool() {
        val defaults = AppFeatureSettings()
        assertFalse(defaults.openRouterBatchProcessing)
        val profileTools = toolServiceItems(emptyList(), emptyMap())
        assertTrue(profileTools.none { it.id == batchEntry.key })
        val plugins = profileTools + batchModePlugin
        assertTrue(batchModePlugin.visibleOn(PluginPage.ALL))
        assertFalse(batchModePlugin.visibleOn(PluginPage.SEARCH))
        assertEquals(PluginSettingsDestination.BATCH, pluginSettingsDestination(batchModePlugin.definition))
        for (query in listOf("batch mode", "OpenRouter batch", "batches", "batch mode plugin", "OpenRouter Batch Processing", "batch jobs")) {
            val entry = SettingsSearchRegistry.search(query).single { it.key == batchEntry.key }
            assertEquals(Route.TOOL_CONNECTIONS, toolSettingsRoute(entry.focus))
            assertEquals(SettingsSearchDestination.TOOLS, entry.destination)
            val matches = sortedToolServices(plugins, query, ToolkitFilter.PLUGINS, ToolkitSort.NAME, { false }, { false })
            assertEquals(batchModePlugin, matches.single { it.id == entry.key })
        }
        fun shown(filter: ToolkitFilter, enabled: Boolean) =
            batchModePlugin in sortedToolServices(plugins, "batch", filter, ToolkitSort.NAME, { enabled }, { false })
        assertFalse(shown(ToolkitFilter.MCP, true))
        assertFalse(shown(ToolkitFilter.ENABLED, false))
        assertTrue(shown(ToolkitFilter.ENABLED, true))
    }
}
