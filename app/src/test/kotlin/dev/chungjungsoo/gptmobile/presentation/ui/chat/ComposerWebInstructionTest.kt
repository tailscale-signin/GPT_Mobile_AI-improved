package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerWebInstructionTest {
    @Test
    fun staleComposerCannotBroadenProfileRestrictions() {
        val composer = MutableStateFlow<WebSearchOptions?>(WebSearchOptions(mode = WebSearchMode.SEARCH))
        for (mode in listOf(WebSearchMode.OFF, WebSearchMode.LINKS_ONLY)) {
            val defaults = WebSearchOptions(mode = mode)
            assertEquals(defaults, ComposerWebSelection(composer, false, "Search the web", defaults).options)
        }
        val turn = ComposerWebSelection(composer, false, "Please don’t   go online")
        assertEquals(WebSearchMode.OFF, turn.options?.mode)
        val newer = WebSearchOptions(mode = WebSearchMode.LINKS_ONLY)
        composer.value = newer
        turn.accepted()
        assertEquals(newer, composer.value)
    }

    @Test
    fun directivesStayWithinTheTurn() {
        val composer = MutableStateFlow<WebSearchOptions?>(null)
        assertEquals(WebSearchMode.OFF, requestedWebMode("Don't search the web for this."))
        assertEquals(WebSearchMode.SEARCH, requestedWebMode("Please search the web for updates"))
        assertEquals(WebSearchMode.LINKS_ONLY, requestedWebMode("Read only these links"))
        assertNull(requestedWebMode("Explain the phrase ‘search the web’"))
        assertNull(ComposerWebSelection(composer, true, "Search the web").options)
        val restricted = WebSearchOptions(mode = WebSearchMode.OFF)
        assertEquals(restricted, ComposerWebSelection(composer, false, "Search the web", restricted).options)
        assertNull(composer.value)
    }
}
