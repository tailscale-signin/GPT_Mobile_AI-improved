package dev.chungjungsoo.gptmobile.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskCallAllowanceTest {
    @Test fun reducedCeilingAccountsForSpentCallsAcrossReceiptAndCheckpointSizes() {
        val receipt = TaskCallAllowance.resolve(32, null, 128, 24, 96, 80)
        assertEquals(TaskCallAllowance(32, 8, TaskCallAllowance.Source.RECORDED_EXECUTION_HIGH_WATER), receipt)
        val saved = TaskCallAllowance.resolve(32, 64, 128, 12, 96, 40)
        assertEquals(TaskCallAllowance(32, 0, TaskCallAllowance.Source.RETAINED_EXECUTION_CHECKPOINT), saved)
    }

    @Test fun onlyConsistentLiveCounterSupersedesHistoricalMeasurements() {
        assertEquals(2, TaskCallAllowance.resolve(32, 2, 128, 64, null, null).remaining)
        assertEquals(null, TaskCallAllowance.resolve(32, 64, null, null, null, null).remaining)
        assertEquals(null, TaskCallAllowance.resolve(32, null, null, null, 32, 64).remaining)
        assertEquals(0, TaskCallAllowance.resolve(0, 0, null, null, null, null).remaining)
    }
}
