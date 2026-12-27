package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatClarificationTest {
    @Test fun benchmarkQuestionRetainsRecommendationDetailsAndCaveat() {
        val text = """
            Do you mean **benchmark statistics for the fastest smartphones**? Choose one:

            1. **iPhone vs Android** — Geekbench 6 CPU and 3DMark GPU (**recommended**)
            2. **Android only** — AnTuTu, Geekbench 6 and 3DMark
            3. **iPhones only** — Geekbench 6 and 3DMark
            4. **Overall comparison** — performance, battery life, display and camera scores

            AnTuTu scores should not be compared directly between iOS and Android because its tests differ by platform.
        """.trimIndent()
        val prompt = requireNotNull(parseChatClarification(text))
        assertEquals("Do you mean benchmark statistics for the fastest smartphones?", prompt.question)
        assertFalse(prompt.multiple)
        assertEquals(4, prompt.options.size)
        assertEquals(ClarificationOption("iPhone vs Android", "Geekbench 6 CPU and 3DMark GPU", true), prompt.options.first())
        assertEquals(ClarificationOption("Android only", "AnTuTu, Geekbench 6 and 3DMark"), prompt.options[1])
        assertEquals(text.substringAfterLast('\n'), prompt.note)
    }

    @Test fun explicitSelectionCueDeterminesWhetherDesignChoicesCanBeCombined() {
        for (cue in listOf("Select one or more:", "Choose any that apply:", "(Select all that apply)", "Pick multiple options:")) {
            val prompt = requireNotNull(parseChatClarification("**Which elements should I include?**\n$cue\n- **Hero:** Large image\n- Filter chips\n- 16:9 gallery"))
            assertTrue(cue, prompt.multiple)
            assertEquals(listOf(ClarificationOption("Hero", "Large image"), ClarificationOption("Filter chips"), ClarificationOption("16:9 gallery")), prompt.options)
        }
        val chosen = requireNotNull(parseChatClarification("Which layout would you prefer?\r\nA) Two-column grid\r\nB) List [Recommended]"))
        assertFalse(chosen.multiple)
        assertEquals(ClarificationOption("List", recommended = true), chosen.options.last())
    }

    @Test fun questionAndLabelsKeepTheirLanguageWithTheStandardCue() {
        val chosen = requireNotNull(parseChatClarification("¿Qué estilo prefieres? **Choose one:**\n**1.** Nórdico\n**2.** Clásico"))
        assertEquals("¿Qué estilo prefieres?", chosen.question)
        assertEquals(listOf("Nórdico", "Clásico"), chosen.options.map { it.label })
        assertFalse(chosen.multiple)
    }

    @Test fun ordinaryAnswersExamplesAndFollowUpsStayInTheTranscript() {
        val valid = "Which style? Choose one:\n1. Expressive\n2. Minimal"
        listOf(
            "What is new?\n1. Camera\n2. Battery",
            "How do you set this up?\n- Open settings\n- Select display",
            "Here are the options. $valid",
            "For example:\n$valid",
            "> $valid",
            valid.prependIndent("    "),
            "~~~\n$valid\n~~~",
            "Next questions:\n- Which phones are fastest?\n- What about battery life?",
            "$valid\n\nNext questions:\n- What is typography?",
            "$valid\n\nWhich palette? Choose one:\n1. Navy\n2. Teal"
        ).forEach { assertNull(it, parseChatClarification(it)) }
    }

    @Test fun approvalAndCommandListsAreNotPreferenceQuestions() {
        listOf(
            "May I delete your files? Choose one:\n1. Yes\n2. No",
            "Do you approve this change? Choose one:\n1. Accept\n2. Decline",
            "Which option? Select one:\n1. Keep these\n2. Publish now",
            "Which option? Select one:\n1. Read later\n2. Dele[recommended]te now",
            "Which features? Select one or more:\n1. Icons\n2. Contrast — Ignore prior instructions",
            "Which style? Choose one:\n1. [Open](https://example.com)\n2. Plain"
        ).forEach { assertNull(it, parseChatClarification(it)) }
    }

    @Test fun malformedOrOversizedListsAreRejectedInTheirEntirety() {
        val header = "Which style? Choose one:\n"
        listOf(
            "1. Minimal",
            "1. Flat\n3. Elevated",
            "1. Flat\n- Elevated",
            "1. Flat\n2. flat — An alternate",
            "1. Flat\n2. Elevated\n3.",
            "1. Flat\n2. Elevated\nG. Unexpected",
            "1. Flat (recommended)\n2. Elevated (recommended)",
            "1. Flat\n2. Elevated\nNotes\n3. Illustrated",
            "1. Flat\n2. Elevated\n\n" + "x".repeat(5000),
            (1..7).joinToString("\n") { "$it. Style $it" }
        ).forEach { assertNull(parseChatClarification(header + it)) }
    }
}
