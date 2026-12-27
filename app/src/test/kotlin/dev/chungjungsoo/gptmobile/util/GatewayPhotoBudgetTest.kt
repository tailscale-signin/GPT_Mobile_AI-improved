package dev.chungjungsoo.gptmobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GatewayPhotoBudgetTest {
    @Test
    fun tenLargePhotosFitWithoutLosingAnyOrChangingTheirOrder() {
        val max = GatewayPhotoBudget.MAX_BYTES
        for (count in 1..10) {
            val limits = GatewayPhotoBudget.shares(List(count) { Long.MAX_VALUE })
            assertEquals(count, limits.size)
            assertTrue(limits.all { it >= max / count })
            assertEquals(max, limits.sum())
        }
        val mixed = GatewayPhotoBudget.shares(listOf(10_000_000, 100_000, 0, 200_000))
        assertEquals(100_000, mixed[1])
        assertEquals(200_000, mixed[3])
        assertEquals((max - 300_000) / 2, mixed[0])
        assertEquals(max, mixed.sum())
        assertThrows(IllegalArgumentException::class.java) { GatewayPhotoBudget.shares(List(11) { 1L }) }
    }
}
