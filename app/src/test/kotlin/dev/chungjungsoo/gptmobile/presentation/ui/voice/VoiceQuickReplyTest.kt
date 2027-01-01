package dev.chungjungsoo.gptmobile.presentation.ui.voice

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceQuickReplyTest {
    @Test fun suggestionsUseAnswerContext() {
        assertEquals(emptyList<VoiceQuickReply>(), voiceQuickReplies(" "))
        val code = voiceQuickReplies("This function returns a value.")
        assertEquals(listOf("Expand", "Explain Further", "Summarize", "Show code", "Explain the code"), code.map { it.label })
        val health = voiceQuickReplies("The treatment has risks.")
        assertEquals(listOf("Expand", "Explain Further", "Summarize", "Risks", "Alternatives"), health.map { it.label })
        assertTrue(code.first().prompt.contains("Avoid repeating"))
        assertTrue(code[1].prompt.contains("step by step"))
        assertTrue(code[2].prompt.contains("important caveats"))
        assertTrue(code.all { it.prompt.contains("Do not take external actions") })
        assertTrue((code.size in 2..5) && (health.size in 2..5))
    }

    @Test fun contextualOptionsWorkAcrossPortugueseAndFrenchTurns() {
        assertEquals("Show code", voiceQuickReplies("Esta função é útil.")[3].label)
        assertEquals("Sources", voiceQuickReplies("Les études récentes indiquent…")[3].label)
        assertEquals("Compare", voiceQuickReplies("Há várias opções.")[3].label)
        assertEquals("Risks", voiceQuickReplies("Les symptômes sont variables.")[3].label)
    }

    @Test fun richAnswersLeadWithACompleteQuestionAndKeepPlaybackControls() {
        val answer = """
            Room transactions group database writes so they either succeed together or roll back on failure.

            Next questions:
            - **Room rollback:** How can I test a Room transaction rollback after a failed write?
        """.trimIndent()
        val replies = voiceQuickReplies(answer)
        assertTrue(replies.first().prompt.contains("How can I test a Room transaction rollback after a failed write?"))
        assertEquals(listOf("Expand", "Explain Further", "Summarize"), replies.takeLast(3).map { it.label })
        assertTrue(replies.size <= 5)
        assertTrue(replies.all { it.prompt.endsWith("Continue in the language of your previous answer. Do not take external actions.") })
    }

    @Test fun voiceRepliesNeverAcceptActionOffersOrSupplyPrivateDetails() {
        val replies = voiceQuickReplies(
            """
                Backups can contain private conversation history. Keep a separate copy before changing the archive.

                Next questions:
                - **Delete backup:** Can you delete the backup now?
                - **Send archive:** Would you like me to send the archive?
                - **Backup account:** Which account are you using?
                - **Backup copy:** How do backups work? Can you send the archive?
            """.trimIndent()
        )
        assertTrue(replies.none { it.prompt.contains("delete the backup") || it.prompt.contains("send the archive") || it.prompt.contains("account are you using") })
    }

    @Test fun voiceReranksGroundedQuestionsAndKeepsAllPlaybackControls() {
        val answer = """
            Room transactions roll back if a database write fails.
            Next questions:
            - **Start Room:** How do I start Room transactions?
            - **Evidence:** What evidence supports Room transactions?
            - **Room assumptions:** What would change the advice about Room transactions?
        """.trimIndent()
        val instant = voiceQuickReplies(answer, IntelligenceEffort.INSTANT)
        val ultra = voiceQuickReplies(answer, IntelligenceEffort.ULTRA)
        assertEquals("Start Room", instant.first().label)
        assertEquals("Room Assumptions", ultra.first().label)
        assertEquals(4, instant.size)
        assertEquals(5, ultra.size)
        assertEquals(instant.takeLast(3), ultra.takeLast(3))
        assertTrue(ultra.all { it.prompt.endsWith("Do not take external actions.") })
    }

    @Test fun spokenAnswersWithoutAQuestionSectionStillRespectTheSlider() {
        val answer = "In this function a Room transaction wraps the writes so they succeed together or roll back on failure."
        val instant = voiceQuickReplies(answer, IntelligenceEffort.INSTANT)
        val pro = voiceQuickReplies(answer, IntelligenceEffort.PRO)
        val ultra = voiceQuickReplies(answer, IntelligenceEffort.ULTRA)
        assertEquals("Show code", instant.last().label)
        assertEquals("Check evidence", pro[3].label)
        assertEquals("What could change?", ultra[3].label)
        assertEquals(instant.take(3), ultra.take(3))
    }

    @Test fun voiceContinuationUsesTheSameEvidenceAtEveryEffortAndNeverResumesAJob() {
        val controls = listOf("Expand", "Explain Further", "Summarize")
        for (effort in IntelligenceEffort.entries.take(6)) {
            for (answer in listOf(
                "End of part 1 of 2.",
                "Should I continue with the next section?",
                "Room transactions can roll back.\nEnd of part 1 of 2.\nNext questions:\n- How can I test Room transactions?"
            )) {
                val replies = voiceQuickReplies(answer, effort)
                assertEquals(listOf("Continue") + controls, replies.map { it.label })
                assertTrue(replies.first().prompt.startsWith("Continue the explanation"))
                assertTrue(replies.first().prompt.endsWith("Do not take external actions."))
            }
            for (answer in listOf(
                "I will delete the backup. Should I proceed?",
                "Which device are you using?",
                "Choose one:\n- Local backup\n- Cloud backup\nShould I proceed?"
            )) {
                assertEquals(controls, voiceQuickReplies(answer, effort).map { it.label })
            }
            assertTrue(voiceQuickReplies("End of part 2 of 2.", effort).none { it.label == "Continue" })
            assertTrue(voiceQuickReplies("Please choose Resume review.", effort).isEmpty())
        }
    }

    @Test fun shortSpokenAnswersAndGroundedQuestionsUseAllSixEffortLevels() {
        val short = "This function returns a value."
        val levels = (0..6).map { IntelligenceEffort.fromSlider(it, ultraEnabled = true) }
        val fallbacks = levels.map { effort -> voiceQuickReplies(short, effort).drop(3) }
        assertEquals(6, fallbacks.distinct().size)
        assertEquals(listOf("Show code", "Quick check", "Show code", "Show code", "Compare approaches", "Check evidence", "What could change?"), fallbacks.map { it.first().label })
        val answer = """
            Android backup restore can stall during database validation. A disk check can isolate storage errors.
            Next questions:
            - **Start backup:** How do I start Android backup restore safely?
            - **Verify restore:** How can I verify Android backup restore?
            - **Restore delays:** Why does Android backup restore take longer?
            - **Compare methods:** What are the trade-offs between Android backup restore methods?
            - **Evidence:** What evidence supports this Android backup restore diagnosis?
            - **Change diagnosis:** What would change this Android backup restore diagnosis?
        """.trimIndent()
        val replies = levels.map { voiceQuickReplies(answer, it).first() }
        assertEquals(listOf("Start Backup", "Verify Restore", "Restore Delays", "Restore Delays", "Compare Methods", "Evidence", "Change Diagnosis"), replies.map { it.label })
        assertTrue(replies.all { "Android backup restore" in it.prompt && it.prompt.endsWith("Do not take external actions.") })
    }
}
