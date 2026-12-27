package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiDemoIntentTest {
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
