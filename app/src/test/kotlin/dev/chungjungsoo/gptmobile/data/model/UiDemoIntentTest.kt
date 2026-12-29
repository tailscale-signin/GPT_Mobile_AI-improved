package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDemoIntentTest {
    @Test
    fun balancedIntentCorpusKeepsDesignsEditsAndRealActionsSeparate() {
        val creations = listOf(
            "Design a menu for headphones", "Sketch a menu for the app", "Mock up a popup", "Demo a pop-up",
            "Design a switch", "Design an example of a toggle", "I want a settings panel", "I need an onboarding screen",
            "Create a website", "Give me a landing page", "Draft a home page", "Build a web app",
            "Design three buttons", "Show me an interactive form", "Visualize a dropdown", "Design a popover",
            "Redesign the login screen", "I want an app layout", "Draw a sidebar", "Create a dashboard",
            "Design a checkbox", "Design some sliders", "Create a profile page", "Generate a UI",
            "Create a dialogue", "Design a modal", "Sketch a bottom sheet", "Render a toolbar",
            "Show me an interactive preview", "Demo the tabs", "Can you design a navigation bar?", "Interactive switches",
            "Crie uma página web", "Desenhe um menu", "Mostra uma janela popup", "Cria um site",
            "Diseña un menú", "Crea una página web", "Montre une fenêtre modale", "Je veux un menu"
        )
        val edits = listOf(
            "Make it lilac", "Make the second one purple", "Try a blue theme", "Move it to the right",
            "Please change the layout", "Keep the palette", "Adjust the background", "Use a wider font",
            "Change the radius", "Animate this", "Now increase the spacing", "Decrease padding",
            "Revise this", "Redesign the previous one", "Make it larger", "Make the first one rounder",
            "Give it a brighter background", "Keep my current choices", "Make it darker and retain my values", "Preserve my selections",
            "Add a slider", "Add a checkbox", "Remove the popup", "Replace the switches",
            "Add a toolbar", "Swap the buttons", "Replace that with tabs", "Add one more",
            "Can you change the color?", "Move the menu up", "Use #8ee8dd", "Make it white",
            "Resize this", "Restyle that", "Convert this to a mobile layout", "Make it desktop size",
            "Muda a cor", "Altera o tema", "Cambia el tema", "Modifie la palette"
        )
        val ordinary = listOf(
            "Show me how to design a popup", "Explain a menu", "What is a slider?", "How do I create a website?",
            "Show me the official website", "Find a website", "Open the menu", "Turn off Bluetooth",
            "Switch to the next tab", "Activate the toggle", "Enable notifications", "Press Save",
            "Make a dinner menu", "Create a wine menu", "Show me a mechanical switch", "Show me a light switch",
            "Create a website in React", "Build a menu using SwiftUI", "Design a modal in Kotlin", "Give me HTML only",
            "Design a menu without a preview", "I need a popup, no demo", "Create a UI. Text only", "Design a switch. No interactive preview.",
            "Generate an image of a website", "Show a photo of a toggle", "/image create a menu", "Translate: show a menu",
            "Implement a website", "Make a menu then commit it", "Deploy the website", "Publish a landing page",
            "Make a network switch", "Debug this UI", "How can I make a switch?", "Show the source code for a UI",
            "Add an event tomorrow", "Keep the groceries cold", "Switch", "Keep my password safe"
        )
        listOf(creations, edits, ordinary).forEach { assertEquals(40, it.size) }
        creations.forEach { assertTrue(it, UiDemoIntent.requested(it)) }
        edits.forEach { assertTrue(it, UiDemoIntent.revision(it)) }
        ordinary.forEach { assertFalse(it, UiDemoIntent.requested(it) || UiDemoIntent.revision(it)) }
        assertTrue(UiDemoIntent.keepChoices("Make it lilac and keep my current choices"))
        assertFalse(UiDemoIntent.keepChoices("Make it lilac but don't keep my current choices"))
        assertFalse(UiDemoIntent.keepChoices("Keep the same layout"))
    }

    @Test fun naturalCreationRequestsGetAnExampleThatTheRendererAccepts() {
        listOf(
            "Design a voice settings popup with switches, a slider and a live waveform.",
            "Mock up a 3D export menu with a file type picker and a confirmation popup.",
            "Design a minimal portfolio website for a 3D studio. Let me open a project.",
            "Show me a better menu for audio settings.",
            "Create a push notification settings popup.",
            "Crie um menu de voz.",
            "Diseña una página web.",
            "Interactive toggle example"
        ).forEach { task ->
            assertTrue(task, UiDemoIntent.requested(task))
            listOf(2048, 8192).forEach { capacity ->
                val prompt = UiDemoIntent.instruction(task, capacity)
                assertEquals(task, "Audio", UiDemoProjection.find(prompt)?.title)
                assertTrue(prompt.contains("waveform"))
                assertTrue(prompt.contains("field"))
                assertTrue(prompt.contains("checkbox"))
            }
        }
    }

    @Test fun actionsExplanationsAndLiteralOutputsDoNotRequestDesigns() {
        listOf(
            "Show me how to build a menu",
            "Turn off notifications",
            "Switch to the interactive website",
            "Design an image of a popup",
            "Design a dinner menu",
            "Create a website, code only",
            "Create a menu in my repo, then push it",
            "How do I design a popup?",
            "Show me the source code for a modal",
            "Translate: Design an interactive UI",
            "Compare benchmark results",
            "```text\nShow a popup\n```",
            "Show me a network switch",
            "Create a website without a demo",
            "Explain this switch",
            "Show me sites to visit in Lisbon",
            "Show me the website for the museum",
            "Build a menu in React",
            "Give me UI design tips"
        ).forEach { task ->
            assertFalse(task, UiDemoIntent.requested(task))
            assertEquals(task, "", UiDemoIntent.instruction(task, 8192, previousDesign = true))
        }
    }

    @Test fun shortEditsRequireAnExistingDesign() {
        listOf("Make it lilac and add Focus mode.", "Use a dark theme and a more angular shape.", "Add a slider").forEach { edit ->
            assertEquals(edit, "", UiDemoIntent.instruction(edit, 4096))
            assertTrue(edit, UiDemoIntent.instruction(edit, 4096, previousDesign = true).contains("preserve unchanged IDs"))
        }
        assertTrue(UiDemoIntent.revision("Show all formats as tabs and add normals."))
        assertFalse(UiDemoIntent.revision("Turn off the lights"))
        assertFalse(UiDemoIntent.revision("Add milk to my shopping list"))
    }
}
