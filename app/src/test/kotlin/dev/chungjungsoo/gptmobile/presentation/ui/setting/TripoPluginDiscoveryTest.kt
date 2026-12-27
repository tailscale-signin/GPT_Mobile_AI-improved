package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TripoPluginDiscoveryTest {
    @Test
    fun explicitCreationSharesOneSettingsIdentityAndIsNeverAnAgentTool() {
        assertEquals(ToolPluginId.TRIPO, tripoPlugin.id)
        assertTrue(toolServiceItems(emptyList(), emptyMap()).none { it.id == tripoPlugin.id })
        assertEquals(PluginSettingsDestination.TRIPO, pluginSettingsDestination(tripoPlugin.definition))
        assertTrue(tripoPlugin.visibleOn(PluginPage.ALL))
        assertFalse(tripoPlugin.hasMcp)
        for (query in listOf("Tripo", "3D Studio", "Image Studio", "GLB", "Tripo plugin", "Image Studio Tripo")) {
            val entry = SettingsSearchRegistry.search(query).single { it.key == ToolPluginId.TRIPO }
            assertEquals(Route.TOOL_CONNECTIONS, toolSettingsRoute(entry.focus))
            assertEquals(ToolPluginId.TRIPO, entry.focus)
            val items = sortedToolServices(listOf(tripoPlugin), query, ToolkitFilter.PLUGINS, ToolkitSort.NAME, { false }, { false })
            assertEquals(tripoPlugin, items.single())
        }
    }
}
