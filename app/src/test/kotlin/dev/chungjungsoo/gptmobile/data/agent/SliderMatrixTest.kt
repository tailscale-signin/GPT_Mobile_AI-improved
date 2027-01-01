package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.context.LlamaReasoningOptions
import dev.chungjungsoo.gptmobile.data.context.ReasoningMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SliderMatrixTest {
    @Test fun sevenPositionsRoundTripWithoutMovingPersistedOrdinals() {
        val levels = IntelligenceEffort.availableLevels(true)
        assertEquals(listOf("INSTANT", "FAST", "MEDIUM", "BALANCED", "DEEP", "PRO", "ULTRA"), levels.map { it.name })
        assertEquals(listOf(0, 1, 6, 2, 3, 4, 5), levels.map { it.ordinal })
        assertEquals(levels.dropLast(1), IntelligenceEffort.availableLevels(false))
        levels.forEachIndexed { index, level ->
            assertEquals(index, level.rank)
            assertEquals(level, IntelligenceEffort.fromSlider(index, true))
            assertEquals(level.availableWhen(false), IntelligenceEffort.fromSlider(index, false))
        }
        levels.zipWithNext().forEach { (lower, upper) ->
            assertTrue(lower.budget.searches <= upper.budget.searches)
            assertTrue(lower.budget.output <= upper.budget.output)
            assertTrue(lower.budget.advisoryCalls <= upper.budget.advisoryCalls)
        }
    }

    @Test fun localSliderRespectsTheMaximumAcrossAllStops() {
        val options = LlamaReasoningOptions(effort = "slider")
        val budgets = IntelligenceEffort.orderedLevels.map { level ->
            requireNotNull(options.resolve(ReasoningMode.AUTO, level).budgetTokens)
        }
        assertEquals(listOf(0, 256, 1024, 1024, 3072, 8192, 8192), budgets)
    }
}
