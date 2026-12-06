package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertTrue
import org.junit.Test

class SoproUnicodeValidationTest {
    @Test
    fun supplementaryCharactersAreAcceptedButIsolatedSurrogatesAreRejected() {
        SoproTextSegments.requireWellFormedUnicode("Olá 🦜 𐍈")
        for (bad in listOf("\uD800", "\uDC00", "Olá\uD800!")) {
            assertTrue(runCatching { SoproTextSegments.requireWellFormedUnicode(bad) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
