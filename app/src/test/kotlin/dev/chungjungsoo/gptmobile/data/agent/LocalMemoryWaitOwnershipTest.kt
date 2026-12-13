package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryWaitOwnershipTest {
    @Test fun ordinaryAndRestoredSingleProfileRunsKeepTheLocalMemoryOwner() {
        for (participants in listOf(emptyList(), listOf("primary"), listOf("primary", "primary"))) {
            assertFalse(localMemoryWaitNeedsResearchCheckpoint("primary", participants, false, false))
        }
    }

    @Test fun foreignOrMultipleProfilesStillRequireTheirResearchCheckpoint() {
        for (participants in listOf(listOf("another"), listOf("primary", "another"), listOf(""))) {
            assertTrue(localMemoryWaitNeedsResearchCheckpoint("primary", participants, false, false))
        }
    }

    @Test fun explicitResearchStageOrConfigurationCannotUseTheOrdinaryMemoryProtocol() {
        for (participants in listOf(emptyList(), listOf("primary"))) {
            assertTrue(localMemoryWaitNeedsResearchCheckpoint("primary", participants, true, false))
            assertTrue(localMemoryWaitNeedsResearchCheckpoint("primary", participants, false, true))
            assertTrue(localMemoryWaitNeedsResearchCheckpoint("primary", participants, true, true))
        }
    }
}
