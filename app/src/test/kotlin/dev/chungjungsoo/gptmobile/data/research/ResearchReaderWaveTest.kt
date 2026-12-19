package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchReaderWaveTest {
    @Test fun occupiedLeaseDoesNotBlockAnotherLeadOnSameHostOrConsumeLastSlot() {
        val wave = ResearchReaderWave(1)
        val attempts = mutableListOf<String>()
        fun lease(work: String): Boolean {
            attempts += work
            return work != "busy"
        }
        assertFalse(wave.admit("a.example", "busy", ::lease))
        assertFalse(wave.full)
        assertFalse(wave.admit("mirror.example", "busy", ::lease))
        assertTrue(wave.admit("a.example", "available", ::lease))
        assertTrue(wave.full)
        assertFalse(wave.admit("b.example", "overflow", ::lease))
        assertEquals(listOf("busy", "available"), attempts)
    }

    @Test fun normalizedHostsAndAliasesAreNotClaimedTwiceWithinAWave() {
        val wave = ResearchReaderWave(2)
        assertTrue(wave.admit("WWW.A.Example.", "one") { true })
        assertFalse(wave.admit("a.example", "two") { error("Duplicate host") })
        assertFalse(wave.admit("mirror.example", "one") { error("Duplicate work") })
        assertTrue(wave.admit("b.example", "two") { true })
        assertTrue(wave.full)
        assertTrue(ResearchReaderWave(1).admit("a.example", "two") { true })
    }

    @Test fun emptyAdmissionNeverTakesALease() {
        val wave = ResearchReaderWave(0)
        assertTrue(wave.full)
        assertFalse(wave.admit("a.example", "one") { error("No slot") })
    }
}
