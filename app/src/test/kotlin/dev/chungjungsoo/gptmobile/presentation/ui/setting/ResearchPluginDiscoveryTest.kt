package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.NewChatType
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.availableNewChatTypes
import dev.chungjungsoo.gptmobile.presentation.common.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchPluginDiscoveryTest {
    private val services = toolServiceItems(emptyList(), emptyMap())
    private val research = services.single { it.id == ToolPluginId.DEEP_RESEARCH }

    @Test
    fun disabledResearchIsDiscoverableInSettingsAndBothPluginLists() {
        val defaults = AppFeatureSettings()
        for (query in listOf("Research Mode", "Deep Research", "research mode plugin", "Research Chat", "Research archive", "papers research")) {
            val target = SettingsSearchRegistry.search(query).single { it.key == "research" }
            assertEquals(SettingsSearchDestination.TOOLS, target.destination)
            assertEquals("research", target.focus)
            assertEquals(Route.TOOL_CONNECTIONS, toolSettingsRoute(target.focus))
            val matches = sortedToolServices(services, query, ToolkitFilter.PLUGINS, ToolkitSort.NAME, { defaults.isToolPluginEnabled(it.id) }, { false })
            for (page in listOf(PluginPage.ALL, PluginPage.SEARCH)) {
                assertEquals(query, research, matches.single { it.id == research.id && it.visibleOn(page) })
            }
        }
        assertFalse(research.visibleOn(PluginPage.AMAZON))
        assertFalse(research.visibleOn(PluginPage.ASSIST))
        assertFalse(services.single { it.id == ToolPluginId.NEWS }.visibleOn(PluginPage.ALL))
        assertFalse(NewChatType.RESEARCH in availableNewChatTypes(defaults))
        assertEquals(PluginSettingsDestination.DEEP_RESEARCH, pluginSettingsDestination(research.definition))
    }

    @Test
    fun rootShortcutRespectsWebPauseAndSharedOptInAcrossToggleChanges() {
        val active = AppFeatureSettings().withToolPluginEnabled(research.id, true)
        assertTrue(NewChatType.RESEARCH in availableNewChatTypes(active))
        assertTrue(active.isToolPluginEnabledForProfile("a", research.id))
        val granted = active.withProfileToolPluginEnabled("a", research.id, true)
        val paused = granted.withToolPluginEnabled(ToolPluginId.WEB_ACCESS, false)
        assertTrue(research.pausedByWebAccess(paused))
        assertFalse(NewChatType.RESEARCH in availableNewChatTypes(paused))
        assertFalse(paused.isToolPluginEnabledForProfile("a", research.id))
        assertTrue(paused.savedToolPluginState(research.id))
        val resumed = paused.withToolPluginEnabled(ToolPluginId.WEB_ACCESS, true)
        assertFalse(research.pausedByWebAccess(resumed))
        assertTrue(resumed.isToolPluginEnabledForProfile("a", research.id))
        assertTrue(resumed.isToolPluginEnabledForProfile("b", research.id))
        assertEquals(1, availableNewChatTypes(resumed).count { it == NewChatType.RESEARCH })
        val disabled = resumed.withToolPluginEnabled(research.id, false)
        assertFalse(NewChatType.RESEARCH in availableNewChatTypes(disabled))
        assertFalse(disabled.isToolPluginEnabledForProfile("a", research.id))
        assertFalse(disabled.isToolPluginEnabledForProfile("b", research.id))
    }
}
