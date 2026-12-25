package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalMemoryWaitOwnershipTest {
    @Test fun blockedMemoryReportNamesTheSafeNextStepWithoutEchoingCheckpointData() {
        val report = localMemoryRecoveryReport("INPUT_CHANGED", 25)
        assertTrue(report.contains("original request"))
        assertTrue(report.contains("25 tool entries"))
        assertTrue(report.contains("before retrying"))
        assertTrue(localMemoryRecoveryReport("TOOL_JOURNAL_CHANGED", 1).contains("1 tool entry."))
        assertTrue(localMemoryRecoveryReport("AUTHORITY_CHANGED", 0).contains("permissions"))
        val unknown = localMemoryRecoveryReport("unexpected private content", 0)
        assertFalse(unknown.contains("private content"))
        assertFalse(unknown.contains("tool entr"))
    }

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
