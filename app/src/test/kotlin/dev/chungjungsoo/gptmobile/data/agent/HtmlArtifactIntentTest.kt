package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun examplesAndQuotedMaterialAreNotInstructions() {
        listOf(
            "What is an HTML preview?",
            "Explain this HTML example",
            "Discuss the phrase \"build an HTML calculator\"",
            "Summarize this:\n```text\nCreate an HTML widget\n```"
        ).forEach { assertFalse(it, HtmlArtifactIntent.requested(it)) }
    }

    @Test fun honorAcceptedFormatAndScriptPreferences() {
        assertEquals("", HtmlArtifactIntent.instruction("Create a calculator. Return only a Markdown table.", 8192, null))
        val plain = HtmlArtifactIntent.instruction("Create a calculator without JavaScript", 8192, null)
        assertTrue(plain.contains("no scripts"))
        val revision = "Revise this HTML preview.\n~~~~html\n<p>Return only a Markdown table.</p>\n~~~~\nRequested changes: Make it blue"
        assertTrue(HtmlArtifactIntent.instruction(revision, 8192, null).contains("```html"))
        assertTrue(HtmlArtifactIntent.instruction("Revise this SVG preview.", 8192, null).contains("```svg"))
    }

    @Test fun longRevisionUsesTrailingInstructionsAndIgnoresEmbeddedDirectives() {
        val source = "<p>Text only. No interactive preview.</p>".repeat(300)
        val request = "Revise this HTML preview.\n~~~~html\n$source\n~~~~\nRequested changes: "
        val revise = HtmlArtifactIntent.instruction(request + "Make this usable without JavaScript", 8192, null)
        assertTrue(revise.contains("no scripts"))
        assertTrue(revise.contains("entire revised document"))
        assertFalse(HtmlArtifactIntent.requested(request + "Text only"))
        assertFalse(HtmlArtifactIntent.requested("Build a calculator " + "x".repeat(65_536)))
    }

    @Test fun everyEffortHasASeparateInstructionAndSmallContextsStayCompact() {
        val task = "Create an interactive calculator"
        val prompts = IntelligenceEffort.entries.map { HtmlArtifactIntent.instruction(task, 8192, it) }
        assertTrue(prompts.all { it.contains("self-contained") })
        assertEquals(IntelligenceEffort.entries.size, prompts.distinct().size)
        assertEquals(prompts.first(), HtmlArtifactIntent.instruction(task, 2048, IntelligenceEffort.ULTRA))
    }
}
