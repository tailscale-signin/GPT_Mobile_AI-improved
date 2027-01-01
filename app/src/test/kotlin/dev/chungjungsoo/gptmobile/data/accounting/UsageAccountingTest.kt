package dev.chungjungsoo.gptmobile.data.accounting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageAccountingTest {
    private val price = ModelPrice("model", 1_000_000, 2_000_000, "test", 0)

    @Test fun optionalCallsLeaveTheSameWriterRoomAcrossTurnAndDay() {
        val hold = WriterReserve(200, 100)
        val budget = SpendBudgetSettings(perTurnMicros = 500, perDayMicros = 700)
        val helper = hold.helperSpend(budget, price)
        assertEquals(100L, helper.perTurnMicros)
        assertEquals(300L, helper.perDayMicros)
        assertEquals(500L, budget.perTurnMicros)
        assertEquals(50, hold.helperTokens(350))
        assertEquals(0, hold.helperTokens(299))
        assertEquals(Int.MAX_VALUE, hold.helperTokens(Int.MAX_VALUE))
        assertEquals(0L, hold.helperSpend(budget.copy(perTurnMicros = 0), price).perTurnMicros)
        assertEquals(SpendBudgetSettings(), hold.helperSpend(SpendBudgetSettings(), null))
    }

    @Test(expected = SpendAllowanceReached::class)
    fun exactWriterCostCannotAccidentallyDisableTheBudget() {
        WriterReserve(200, 100).helperSpend(SpendBudgetSettings(perDayMicros = 400), price)
    }

    @Test(expected = SpendAllowanceReached::class)
    fun uncertainPriceCannotConsumeTheFinalAnswer() {
        WriterReserve(200, 100).helperSpend(SpendBudgetSettings(perTurnMicros = 1_000), null)
    }

    @Test fun repeatedCumulativeSnapshotsAreNotSummed() {
        assertEquals(120, mergeUsageCount(120, 120, true))
        assertEquals(120, mergeUsageCount(120, 40, true))
        assertEquals(150, mergeUsageCount(120, 150, true))
    }

    @Test fun deltasSaturateAndInvalidCountersDoNotOverwriteUsage() {
        assertEquals(150, mergeUsageCount(120, 30, false))
        assertEquals(Int.MAX_VALUE, mergeUsageCount(Int.MAX_VALUE - 2, 9, false))
        assertEquals(120, mergeUsageCount(120, -1, true))
        assertNull(mergeUsageCount(null, -1, false))
    }
}
