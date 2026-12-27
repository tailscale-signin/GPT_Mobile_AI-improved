package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.model.QuestionFrequency
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DesignClarificationTest {
    @Test fun offersOneRelevantDecisionAndPreservesThePreviewRequest() {
        val examples = mapOf(
            "Can you design a voice settings popup?" to "Clean and spacious",
            "Help design a new dashboard." to "Key numbers first",
            "Create a portfolio website for a 3D studio" to "Visual showcase"
        )
        examples.forEach { (draft, label) ->
            val prompt = requireNotNull(designClarification(draft, QuestionFrequency.MORE)) { draft }
            assertFalse(prompt.multiple)
            assertTrue(prompt.options.any { it.label == label })
            assertEquals(1, prompt.options.count { it.recommended })
            assertTrue(prompt.options.all { it.detail.isNotBlank() })
            prompt.options.forEach {
                val answered = "$draft\n\nDesign direction: ${it.label}"
                assertTrue(answered, UiDemoIntent.requested(answered))
                assertNull(answered, designClarification(answered, QuestionFrequency.MORE))
            }
            assertNull(designClarification(draft, QuestionFrequency.BALANCED))
            assertNull(designClarification(draft, QuestionFrequency.FEWER))
        }
    }

    @Test fun openSettingsBriefCanCombineSectionsWithoutReaskingAboutASpecificPanel() {
        val prompt = requireNotNull(designClarification("Design a new settings screen", QuestionFrequency.MORE))
        assertTrue(prompt.multiple)
        assertEquals(listOf("Appearance", "Notifications", "Privacy", "Accessibility"), prompt.options.map { it.label })
        assertTrue(prompt.options.none { it.recommended })
        assertFalse(requireNotNull(designClarification("Design a voice settings panel", QuestionFrequency.MORE)).multiple)
    }

    @Test fun avoidsRevisionsExplicitBriefsOptOutsAndOtherIntents() {
        listOf(
            "Design a neon dashboard", "Design a dark dashboard", "Make a mint settings popup", "Design a website with #123abc",
            "Create a minimalist landing page", "Create a new dashboard with the same layout",
            "Redesign this menu", "Make it a popup", "Create a menu like the previous one",
            "Design three landing pages", "Show me 2 different menus", "Design a few UI variations",
            "Create a dashboard, no follow-up questions", "Design a menu and don't ask me anything",
            "Create a dashboard. You decide.", "Design a popup without a preview", "Design a UI and surprise me",
            "Create a website in React", "Design a menu and export the code", "Write docs for a website",
            "Design an API for my dashboard", "Create a website and push it", "Create a dinner menu",
            "Create a dashboard.\n\nNo interactive preview.", "Create a new UI " + "a".repeat(512),
            "Create a dashboard and send a report", "Make a menu in my repo", "Design a menu, then run tests", "Open the menu", "/image create a UI",
            "How do I design a popup?", "Explain UI design", "Compare Android phones", ""
        ).forEach { assertNull(it, designClarification(it, QuestionFrequency.MORE)) }
    }
}
