package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketForcedAlignmentMemoryPolicyTest {
    @Test
    fun unknownInvalidOrLowMemoryNeverAdmitsAlignment() {
        listOf(null, -1L, 0L).forEach { bytes ->
            assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(bytes, false, false))
            assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(bytes, false, true))
        }
        assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(Long.MAX_VALUE, true, false))
        assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(Long.MAX_VALUE, true, true))
    }

    @Test
    fun loadingAndResidentInferenceHaveSeparateAdmissionBoundaries() {
        val load = PocketForcedAlignmentMemoryPolicy.LOAD_RESERVE_BYTES
        val resident = PocketForcedAlignmentMemoryPolicy.RESIDENT_RESERVE_BYTES
        assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(load - 1, false, false))
        assertTrue(PocketForcedAlignmentMemoryPolicy.canAlign(load, false, false))
        assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(resident - 1, false, true))
        assertTrue(PocketForcedAlignmentMemoryPolicy.canAlign(resident, false, true))
        assertFalse(PocketForcedAlignmentMemoryPolicy.canAlign(resident, false, false))
    }
}
