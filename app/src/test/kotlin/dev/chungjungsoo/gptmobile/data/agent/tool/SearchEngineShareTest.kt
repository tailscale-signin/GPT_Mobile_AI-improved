package dev.chungjungsoo.gptmobile.data.agent.tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchEngineShareTest {
    @Test fun topicsSpreadEvenlyAndFewEnginesAreAllAsked() {
        for (engines in 3..8) {
            val asked = (0..3).map { requireNotNull(SearchEngineShare(it).select((10 until 10 + engines).toList())) }
            assertTrue(asked.all { it.size == SearchEngineShare.ENGINES_PER_TOPIC })
            val load = asked.flatten().groupingBy { it }.eachCount().values
            assertTrue("$engines engines: $asked", load.max() <= 3)
        }
        assertEquals(setOf(0, 1), SearchEngineShare(0).select(listOf(0, 1, 2, 3)))
        assertEquals(setOf(2, 3), SearchEngineShare(1).select(listOf(0, 1, 2, 3)))
        assertNull(SearchEngineShare(1).select(listOf(4, 5)))
    }
}
