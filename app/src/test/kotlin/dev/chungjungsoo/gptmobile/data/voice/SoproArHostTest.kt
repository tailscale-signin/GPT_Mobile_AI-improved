package dev.chungjungsoo.gptmobile.data.voice

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoproArHostTest {
    @Test
    fun prefixAndMasksRespectRealLengthAndCausalOrder() {
        val prefix = SoproArHost.prefix(FloatArray(8 * 512) { 1f }, FloatArray(512) { 2f }, FloatArray(120 * 512) { 3f }, FloatArray(512) { 4f })
        assertEquals(130, prefix.length)
        assertEquals(2f, prefix.embeddings[8 * 512], 0f)
        assertEquals(3f, prefix.embeddings[9 * 512], 0f)
        assertEquals(4f, prefix.embeddings[129 * 512], 0f)
        assertEquals(0f, prefix.embeddings[130 * 512], 0f)
        assertEquals(1f, prefix.selector()[129], 0f)
        assertEquals(1f, prefix.selector().sum(), 0f)
        assertEquals(-10_000f, prefix.bias()[1], 0f)
        assertEquals(0f, prefix.bias()[129 * 256 + 129], 0f)
        assertEquals(-10_000f, prefix.bias()[255 * 256 + 130], 0f)
        assertEquals(0f, SoproArHost.stepBias(130)[130], 0f)
        assertEquals(-10_000f, SoproArHost.stepBias(130)[131], 0f)
        val (cosine, sine) = SoproArHost.rotary(0)
        assertTrue(cosine.all { it == 1f } && sine.all { it == 0f })
    }

    @Test
    fun packedCacheCopiesEachHeadWithoutLeakingPadding() {
        val cache = SoproArHost.Cache()
        val prefill = FloatArray(96 * 256 * 64) { index -> (index / (256 * 64) + 1).toFloat() }
        cache.initialize(prefill, prefill, 130) {}
        assertEquals(130, cache.position)
        assertEquals(96f, cache.keys[(95 * 1_024 + 129) * 64], 0f)
        assertEquals(0f, cache.keys[(95 * 1_024 + 130) * 64], 0f)
        val row = FloatArray(96 * 64) { 7f }
        cache.append(row, row) {}
        assertEquals(131, cache.position)
        assertEquals(7f, cache.values[(95 * 1_024 + 130) * 64], 0f)
        assertEquals(0f, cache.values[(95 * 1_024 + 131) * 64], 0f)
    }

    @Test
    fun bosNeverEmittedAndEosAllowedOnlyAfterMinimumSteps() {
        val logits = FloatArray(4_377) { -100f }.apply {
            this[42] = 2f
            this[SoproArHost.BOS] = 100f
            this[SoproArHost.EOS] = 99f
        }
        assertEquals(42, SoproArHost.sample(logits, false, .5, 0f))
        assertEquals(SoproArHost.EOS, SoproArHost.sample(logits, true, .5, 0f))
        var calls = 0
        val result = SoproArHost.generate(logits, 20, {}, { .5 }) {
            calls++
            logits
        }
        assertTrue(result.endedByEos)
        assertEquals(9, result.tokens.size)
        assertTrue(result.tokens.all { it == 42 })
        assertEquals(9, calls)
        val bounded = SoproArHost.generate(logits, 2, {}, { .5 }) { logits }
        assertFalse(bounded.endedByEos)
        assertEquals(2, bounded.tokens.size)
        assertTrue(runCatching { SoproArHost.generate(logits, 20, { throw CancellationException() }, { .5 }) { logits } }.exceptionOrNull() is CancellationException)
    }
}
