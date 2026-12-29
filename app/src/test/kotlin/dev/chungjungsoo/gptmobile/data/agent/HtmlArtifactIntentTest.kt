package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.*
import org.junit.Test

class HtmlArtifactIntentTest {
    @Test fun examplesAndRevisionsUseTheArtifactWriter() {
        listOf("Show me how compound interest works", "Explain planetary orbits", "Create an interactive calculator", "Revise this HTML preview.").forEach {
            assertTrue(it, HtmlArtifactIntent.requested(it))
        }
    }

    @Test fun nativeDemosChartsAndOptOutsArePreserved() {
        listOf("Design an interactive settings menu", "Compare processors in a chart", "Debug my HTML", "Create an HTML preview. No interactive preview.", "Create a calculator in my repository", "How do I build a calculator?", "Create a simulation. Text only").forEach {
            assertFalse(it, HtmlArtifactIntent.requested(it))
        }
    }

    @Test fun everyEffortHasASeparateInstructionAndSmallContextsStayCompact() {
        val task = "Create an interactive calculator"
        val prompts = IntelligenceEffort.entries.map { HtmlArtifactIntent.instruction(task, 8192, it) }
        assertTrue(prompts.all { it.contains("self-contained") })
        assertEquals(IntelligenceEffort.entries.size, prompts.distinct().size)
        assertEquals(prompts.first(), HtmlArtifactIntent.instruction(task, 2048, IntelligenceEffort.ULTRA))
    }
}
