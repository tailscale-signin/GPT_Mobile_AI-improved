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

    @Test fun asksForOnePurposeOrCombinableFeaturesAccordingToTheComponent() {
        val examples = listOf(
            Triple("Mock up a pop-up", "Confirmation dialog", false),
            Triple("Can you preview a modal for my app?", "Feature tip", false),
            Triple("Design a mobile menu", "Navigate between sections", false),
            Triple("Demo an interactive dropdown", "Filter a list", false),
            Triple("Create an onboarding screen for a music app", "Feature tour", true),
            Triple("Design a new onboarding form", "Preference picker", true),
            Triple("Design a toggle", "On and off labels", true),
            Triple("Show me interactive switches", "Live feedback", true),
            Triple("Design an interactive form", "Feedback form", false),
            Triple("Mock up a slider", "Audio level", false),
            Triple("Show me interactive controls", "Drop-down menus", true),
            Triple("Design a dashboard and let me choose the style", "Compact and organised", false),
            Triple("Design a question popup", "Multiple selections", false),
            Triple("Mock up a multiple-choice dialog for my app", "Single choice", false),
            Triple("Create popup questions", "Single choice", false),
            Triple("Preview a popup with multiple choices", "Multiple selections", false),
            Triple("Design a mobile chat screen", "Question popups", true),
            Triple("Build a chat UI for my app", "Suggested replies", true)
        )
        examples.forEach { (draft, example, multiple) ->
            val prompt = requireNotNull(designClarification(draft, QuestionFrequency.MORE)) { draft }
            assertEquals(draft, multiple, prompt.multiple)
            assertTrue(draft, prompt.options.any { it.label == example })
            assertEquals(draft, if (multiple) 0 else 1, prompt.options.count { it.recommended })
            assertTrue(draft, prompt.options.all { it.detail.isNotBlank() })
            val choices = if (multiple) listOf(prompt.options) else prompt.options.map { listOf(it) }
            choices.forEach { selected ->
                val answered = "$draft\n\nDesign direction: " + selected.joinToString(", ") { it.label }
                assertTrue(answered, UiDemoIntent.requested(answered))
                assertNull(answered, designClarification(answered, QuestionFrequency.MORE))
            }
            assertNull(draft, designClarification(draft, QuestionFrequency.BALANCED))
            assertNull(draft, designClarification(draft, QuestionFrequency.FEWER))
        }
    }

    @Test fun requestedPaletteOffersThemesSupportedByThePreview() {
        for (draft in listOf("Design a colour palette for my dashboard", "Create a UI, ask me about the theme", "Mock up a menu and let me choose the color scheme")) {
            val prompt = requireNotNull(designClarification(draft, QuestionFrequency.MORE)) { draft }
            assertFalse(prompt.multiple)
            val themes = prompt.options.map { it.label.lowercase() }
            assertEquals(setOf("mint", "lilac", "amber", "paper", "ink"), themes.toSet())
            assertEquals(themes, prompt.options.map { it.previewTheme })
            assertEquals(1, prompt.options.count { it.recommended })
            val contract = UiDemoIntent.instruction(draft, 8192)
            themes.forEach { theme ->
                assertTrue(theme, theme in contract)
                val answered = "$draft\n\nDesign direction: $theme"
                assertTrue(answered, UiDemoIntent.requested(answered))
                assertNull(answered, designClarification(answered, QuestionFrequency.MORE))
            }
        }
    }

    @Test fun broadBenchmarkPhrasingsAskForScopeOnlyWhenStillOpen() {
        for (draft in listOf("Compare smartphone benchmarks", "Show me the fastest phone benchmark scores", "Compare benchmark results for the latest smartphones")) {
            val comparison = requireNotNull(draftClarification(draft, QuestionFrequency.MORE, firstTurn = true)) { draft }
            assertEquals("Comparison scope", comparison.field)
            assertEquals("Android only", comparison.prompt.options[1].label)
            assertNull(draft, draftClarification(draft, QuestionFrequency.MORE, firstTurn = false))
            assertNull(draft, draftClarification(draft, QuestionFrequency.BALANCED, firstTurn = true))
        }
        val research = "Research phone benchmarks"
        assertNull(draftClarification(research, QuestionFrequency.MORE, firstTurn = false))
        assertEquals("Comparison scope", draftClarification(research, QuestionFrequency.MORE, firstTurn = false, research = true)?.field)
        for (draft in listOf("Compare Android smartphone benchmarks", "Compare phone benchmarks by price", "Research recent iPhone benchmark results", "Compare phone benchmark scores for gaming")) {
            assertNull(draft, draftClarification(draft, QuestionFrequency.MORE, firstTurn = true, research = true))
        }
    }

    @Test fun avoidsRevisionsExplicitBriefsOptOutsAndOtherIntents() {
        listOf(
            "Show me Apple’s website", "Show me the menu for Central Cafe", "Give me the link to my dashboard",
            "Design a mobile chat screen in Flutter", "Design a menu in Figma", "Create a popup, don't interrupt me",
            "Design a question popup with checkboxes", "Design a single-choice dialog", "Design a multi-select popup",
            "Design a popup asking for permission", "Create popup questions for the existing app", "Design a dashboard, never ask",
            "Create a lilac theme for my dashboard", "Design an interactive form with a rating slider",
            "Design a dark dashboard and let me choose the theme", "Create a menu and let me choose the style, no questions",
            "Design a dashboard and choose the palette", "Design a violet login form", "Create a slider from 0 to 100",
            "Create interactive controls for approval", "Make a UI, ask me about the theme and deploy it",
            "Design a neon dashboard", "Design a dark dashboard", "Make a mint settings popup", "Design a website with #123abc",
            "Create a minimalist landing page", "Create a new dashboard with the same layout",
            "Redesign this menu", "Make it a popup", "Create a menu like the previous one",
            "Design three landing pages", "Show me 2 different menus", "Design a few UI variations",
            "Design a menu with icons", "Design an onboarding form including age and location",
            "Create an interactive switch labeled Quiet hours", "Create a popup showing the remaining time",
            "Preview a modal, skip questions", "Design a dashboard and a popup", "Demo a network switch",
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
