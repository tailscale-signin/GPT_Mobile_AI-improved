package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualPresentationPolicyTest {
    private fun prompt(
        request: String,
        capacity: Int = 8192,
        automatic: Boolean = true,
        frequency: String = "Rich",
        preferGraphs: Boolean = true,
        pro: Boolean = false
    ) = VisualPreferences.instruction(request, capacity, pro, automatic, frequency, preferGraphs, verification = true)

    @Test fun populationQuestionSuggestsAValidatedTrendWithoutDemandingAChart() {
        val request = "Has global depopulation begun?"
        val instruction = prompt(request)
        assertEquals(VisualIntentPlanner.View.TREND, VisualIntentPlanner.suggest(request))
        assertFalse(AnswerDataset.requiresGraph(request))
        assertTrue("gptmobile-visual" in instruction)
        assertTrue("projections in caption" in instruction)
        assertTrue("distinct insight" in instruction)
        assertTrue("Never invent" in instruction)
        assertTrue("Recalculate differences" in instruction)
        val example = instruction.substringAfter("Example shape: ").substringBefore(". Replace")
        assertEquals("line", AnswerDataset.parse(example)?.type)
        assertTrue(AnswerVisualCompletion.failures(request, "There are no reliable data.").isEmpty())
    }

    @Test fun identifiesCommonShapesAndNumericRecordsWithoutMagicWords() {
        assertEquals(VisualIntentPlanner.View.COMPARISON, VisualIntentPlanner.suggest("A vs. B"))
        assertEquals(VisualIntentPlanner.View.TABLE, VisualIntentPlanner.suggest("Tabulate the comparison"))
        assertEquals(VisualIntentPlanner.View.TIMELINE, VisualIntentPlanner.suggest("Put events on a timeline"))
        assertEquals(VisualIntentPlanner.View.METRICS, VisualIntentPlanner.suggest("Key figures in the dashboard"))
        assertTrue("matching units array" in prompt("Key figures", 4096))
        assertTrue("stated whole" in prompt("Market shares?", 4096))
        assertTrue("gptmobile-visual" in prompt("North 13, South 25, West 41", 4096))
        assertTrue("gptmobile-visual" in prompt("What are the forecasts?", 4096))
        assertEquals("", prompt("Hello", 128000))
        assertEquals("", prompt("Is 4.12.6 available?"))
        assertEquals("", prompt("Show benchmark results", 2048))
    }

    @Test fun respectsOptOutAndStructuredOutputsAcrossPromptPaths() {
        for (
        request in listOf(
            "Compare growth without graphs",
            "Compare prices in JSON only",
            "Show benchmark data as CSV",
            "Compare prices in one sentence",
            "Show results in a Markdown table",
            "Compare returns in exactly 20 words",
            "Compare rates in bullet points",
            "Forecast costs, prose only"
        )
        ) {
            assertEquals(request, "", prompt(request, pro = true))
            assertEquals(request, "", VisualPreferences.instantInstruction(request, 512))
        }
        assertEquals("", prompt("Compare prices", automatic = false))
        assertEquals("", prompt("Provide a timeline", frequency = "Minimal"))
        assertTrue("gptmobile-visual" in prompt("Plot annual sales", automatic = false, frequency = "Minimal"))
    }

    @Test fun richAndAdaptiveRespectPreferenceAndAvoidRedundantPlots() {
        val adaptive = prompt("Compare prices", frequency = "Adaptive")
        assertTrue("gptmobile-visual" in adaptive)
        assertFalse("second compact visual" in adaptive)
        assertTrue("Prefer tables" in prompt("Compare prices", preferGraphs = false))
        assertTrue("verified source URLs" in prompt("Results by year", pro = true))
        assertTrue(prompt("Show benchmark results", 4096).length < 1600)
    }

    @Test fun compactInstantWriterAddsNoSchemaForSmallLookups() {
        assertEquals("", VisualPreferences.instantInstruction("Population growth?", 192))
        assertEquals("", VisualPreferences.instantInstruction("Population growth?", 256))
        assertEquals("", VisualPreferences.instantInstruction("Hello", 512))
        val hint = VisualPreferences.instantInstruction("Population growth?", 512)
        assertTrue("Markdown table" in hint)
        assertFalse("gptmobile-visual" in hint)
    }
}
