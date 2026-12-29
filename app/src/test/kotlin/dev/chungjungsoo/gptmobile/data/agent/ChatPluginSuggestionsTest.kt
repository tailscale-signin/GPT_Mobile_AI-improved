package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.catalog.GitHubMarketplaceCatalog
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPluginSuggestionsTest {
    @Test
    fun `location questions offer device location`() {
        listOf("What's my location?", "What is my location?", "Where am I?").forEach {
            assertEquals(ToolPluginId.DEVICE_LOCATION, ChatPluginSuggestions.find(it).first().id)
        }
    }

    @Test
    fun `negated and explanatory requests do not suggest permissions`() {
        listOf("Do not use my location", "Explain device location", "How does GPS work?", "What is a location?").forEach {
            assertTrue(ChatPluginSuggestions.find(it).isEmpty())
        }
    }

    @Test
    fun `marketplace suggestions retain the exact package identity`() {
        val entry = GitHubMarketplaceCatalog.packages.first { it.canConnect }
        val result = ChatPluginSuggestions.find("Use ${entry.preset.name}").first { it.id == entry.id }
        assertEquals(entry, result.marketplace)
    }

    @Test
    fun `unrelated text and quoted examples do not request setup`() {
        assertTrue(ChatPluginSuggestions.find("Hello there").isEmpty())
        assertTrue(ChatPluginSuggestions.find("\"Where am I?\" is an example").isEmpty())
    }
}
