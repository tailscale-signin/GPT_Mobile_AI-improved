package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproTextSegmentsTest {
    private fun limited(text: String): IntArray {
        val count = text.trim().split(Regex("\\s+")).size
        if (count > 4) throw SoproTextTokenLimit()
        return IntArray(count + 2)
    }

    @Test
    fun exactSourceCoverageAndAccentsSurviveSentenceAndWordSplits() {
        val source = "  Olá, São Miguel! Queres vir comigo amanhã?  Vamos às Furnas.\nAté já.  "
        val plans = SoproTextSegments.plan(source, {}, ::limited)
        assertTrue(plans.size > 1)
        assertEquals(source, plans.joinToString("") { it.text })
        assertEquals(0, plans.first().start)
        assertEquals(source.length, plans.last().end)
        assertTrue(plans.zipWithNext().all { (a, b) -> a.end == b.start })
        assertTrue(plans.all { it.text == source.substring(it.start, it.end) && it.tokens.size <= 127 })
    }

    @Test
    fun aShortPhraseRemainsOneNativeInput() {
        val source = "Bom dia, Açores!"
        val plans = SoproTextSegments.plan(source, {}, ::limited)
        assertEquals(1, plans.size)
        assertEquals(source, plans.single().text)
    }

    @Test
    fun oversizedWordReservedTagsAndUnexpectedErrorsFailWithoutTruncation() {
        assertTrue(runCatching { SoproTextSegments.plan("palavramuitolonga", {}) { throw SoproTextTokenLimit() } }.exceptionOrNull() is SoproTextTokenLimit)
        assertTrue(runCatching { SoproTextSegments.plan("Olá <|lang_en|>", {}, ::limited) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { SoproTextSegments.plan("Olá.", {}) { error("invalid tokenizer") } }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { SoproTextSegments.plan("Olá.", { throw CancellationException() }, ::limited) }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun planCannotEmitAnUnboundedNumberOfSegments() {
        val source = List(100) { "olá" }.joinToString(" ")
        val failure = runCatching {
            SoproTextSegments.plan(source, {}) {
                if (it.trim().contains(' ')) throw SoproTextTokenLimit()
                intArrayOf(1)
            }
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("SOPRO_SEGMENT_LIMIT", failure?.message)
    }
}
