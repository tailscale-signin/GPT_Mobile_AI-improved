package dev.chungjungsoo.gptmobile.presentation.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class FavoritePlainTextTest {
    @Test
    fun stripsFormattingButPreservesTheDestination() {
        assertEquals("Read this (https://example.org)", favoritePlainText("**Read** [this](https://example.org)"))
    }

    @Test
    fun preservesLiteralCodeAndIdentifiers() {
        assertEquals("a_b_c and **literal**", favoritePlainText("a_b_c and `**literal**`"))
        assertEquals("a * b", favoritePlainText("```kotlin\na * b\n```"))
    }

    @Test
    fun handlesEmptyAndMultilineText() {
        assertEquals("", favoritePlainText(""))
        assertEquals("Title\n\nBody", favoritePlainText("# Title\n\nBody"))
    }
}
