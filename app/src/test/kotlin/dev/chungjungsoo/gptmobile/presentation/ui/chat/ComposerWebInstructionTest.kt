package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerWebInstructionTest {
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
