package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.WebSearchMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerWebSelectionTest {
    private val keywords = WebSearchOptions(mode = WebSearchMode.SEARCH, query = "library hours")
    private val composer = MutableStateFlow<WebSearchOptions?>(keywords)

    @Test fun forcedSearchStaysWithTheAcceptedTurnAndIsNotReused() {
        val turn = ComposerWebSelection(composer, translationOnly = false)
        assertEquals(keywords, composer.value)
        turn.accepted()
        assertEquals(keywords, turn.options)
        assertNull(ComposerWebSelection(composer, translationOnly = false).options)
    }

    @Test fun translationSuppressesKeywordsAndLinksButConsumesTheSelectionOnAcceptance() {
        val turn = ComposerWebSelection(composer, translationOnly = true)
        assertNull(turn.options)
        assertFalse(turn.includeLinks(profileUsesLinksOnly = true))
        assertEquals(keywords, composer.value)
        turn.accepted()
        assertNull(composer.value)
    }

    @Test fun failedAdmissionLeavesTheSelectionForRetry() {
        val failed = ComposerWebSelection(composer, translationOnly = true)
        assertNull(failed.options)
        val retry = ComposerWebSelection(composer, translationOnly = false)
        assertEquals(keywords, retry.options)
        retry.accepted()
        assertNull(composer.value)
    }

    @Test fun anOlderSaveCannotDiscardANewerSelection() {
        val first = ComposerWebSelection(composer, translationOnly = false)
        val next = WebSearchOptions(mode = WebSearchMode.OFF)
        composer.value = next
        first.accepted()
        assertEquals(next, composer.value)
        assertEquals(keywords, first.options)
    }

    @Test fun explicitOptionsTakePrecedenceOverProfileLinkHandling() {
        assertFalse(ComposerWebSelection(composer, false).includeLinks(profileUsesLinksOnly = true))
        composer.value = WebSearchOptions(mode = WebSearchMode.LINKS_ONLY)
        assertTrue(ComposerWebSelection(composer, false).includeLinks(profileUsesLinksOnly = false))
        composer.value = null
        assertTrue(ComposerWebSelection(composer, false).includeLinks(profileUsesLinksOnly = true))
        assertFalse(ComposerWebSelection(composer, false).includeLinks(profileUsesLinksOnly = false))
    }
}
