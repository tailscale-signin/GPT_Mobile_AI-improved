package dev.chungjungsoo.gptmobile.data.voice

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproTokenizerTest {
    @Test
    fun portugueseTextKeepsAccentsAndSentencePunctuation() {
        assertEquals("Olá, São Miguel!", SoproTokenizer.prepareText("  olá ,\u00a0São Miguel ! "))
        assertEquals("Queres vir amanhã?", SoproTokenizer.prepareText("queres\nvir amanhã?"))
        assertEquals("Açores...", SoproTokenizer.prepareText("açores…"))
        assertEquals("Bom dia.", SoproTokenizer.prepareText("bom dia"))
        assertEquals("Disse \"sim\".", SoproTokenizer.prepareText("disse “sim”"))
        assertTrue(runCatching { SoproTokenizer.prepareText(" \t\n ") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun corruptTokenizerCannotBeAdmittedEvenAtPinnedLength() {
        val path = Files.createTempFile("sopro-tokenizer", ".model")
        try {
            Files.write(path, ByteArray(370_821))
            assertTrue(runCatching { SoproTokenizer.open(path.toFile()) }.exceptionOrNull() is IllegalArgumentException)
        } finally {
            Files.deleteIfExists(path)
        }
    }
}
