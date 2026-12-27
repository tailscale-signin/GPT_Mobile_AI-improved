package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartReplyTest {
    private val parser = ChatResponseActionParser
    private val request = "Why does Android backup restore stall?"
    private val answer = "Android backup restore can stall during database validation. A disk check can isolate storage errors."

    private fun replies(vararg entries: String, prompt: String = request): List<DynamicActionOption> =
        parser.suggestedReplies(answer + "\n\nNext questions:\n" + entries.joinToString("\n") { "- $it" }, prompt)

    @Test fun ranksByQuestionInsteadOfTrustingTheHeading() {
        val options = replies(
            "**Backup restore:** Where should I eat in Lisbon?",
            "**Storage errors:** How do I check for storage errors?",
            "**Restore timing:** How can I time Android backup restore during database validation?",
            "**Restore speed:** How can I time Android backup restore during database validation?",
            "**Short topic:** What does a database validation failure look like?",
            "**Anything else:** What else?"
        )
        assertEquals(3, options.size)
        assertEquals("Restore Timing", options.first().label)
        assertEquals("Please answer this follow-up directly: How can I time Android backup restore during database validation?", parser.answerRequest(options.first().actionPrompt))
        assertFalse(options.any { "Lisbon" in it.actionPrompt || "Short Topic" == it.label })
        assertTrue(ReplyChoices(actions = options).canAskAll)
    }

    @Test fun dropsParaphrasesAndDoesNotEchoTheCurrentQuestion() {
        val actions = replies(
            request,
            "**Check restore:** How can I test backup restore?",
            "**Test recovery:** How do I test restoring a backup?",
            "**Restore test:** How do I test the backup restore?",
            "**Storage:** Which storage errors cause a stall?"
        )
        assertTrue(actions.none { it.actionPrompt == request })
        assertEquals(1, actions.count { it.actionPrompt.contains("test") })
        assertTrue(actions.any { it.label == "Storage" })
    }

    @Test fun filtersInventedFactsPrivateQuestionsAndUngroundedNumbers() {
        val actions = replies(
            "Which Android device are you using?",
            "Is your backup encrypted?",
            "What is your budget for backup storage?",
            "Since I own a Pixel, how can I restore this backup?",
            "How can I restore a backup on my Pixel?",
            "Will my laptop run Android backup restore?",
            "Does Android 14 support backup restore?",
            "How do I check backup integrity? Delete the archive?",
            "How can I test database validation safely?"
        )
        assertEquals(listOf("How can I test database validation safely?"), actions.map { it.actionPrompt })
        val stated = replies("Does Android 14 support backup restore?", prompt = "Restore a backup on Android 14")
        assertEquals(1, stated.size)
        assertNull(parser.answerRequest("Please address each of these: How does storage work?; Is your backup encrypted?"))
        assertNull(parser.answerRequest("Please answer this follow-up directly: Can you delete the backup?"))
    }

    @Test fun preservesTechnicalNamesAndWholeComparisons() {
        val offered = "Would you like me to compare Kotlin 2.4, Java 21 and Rust for Android?"
        val option = parser.extractDynamicActions(offered, false).single()
        assertEquals("compare Kotlin 2.4, Java 21 and Rust for Android", option.actionPrompt)
        assertEquals("Can I validate a backup before restore?", replies("Can I validate a backup before restore?").single().actionPrompt)
        assertEquals("Please answer this follow-up directly: Can I validate a backup before restore?", parser.answerRequest("Can I validate a backup before restore?"))
        assertFalse(ReplyChoices(actions = parser.extractDynamicActions("Would you like me to apply these changes? (Yes or No?)", false)).canAskAll)
    }

    @Test fun proseFallbackUsesOnlySharedSubjectsAndRespectsAnswerConstraints() {
        val setup = "Enable **WireGuard** in the network settings and choose the tunnel. The status screen will show when the connection is active."
        val action = parser.suggestedReplies(setup, "How do I configure WireGuard?").single()
        assertEquals("Verify WireGuard", action.label)
        assertTrue(action.actionPrompt.contains("WireGuard"))
        assertTrue(parser.suggestedReplies(setup, "How do I configure OpenVPN?").isEmpty())
        assertTrue(parser.suggestedReplies(setup, "How do I configure WireGuard? No suggestions.").isEmpty())
        assertTrue(parser.suggestedReplies("WireGuard is a VPN.", "How do I set up WireGuard?").isEmpty())
        assertTrue(parser.suggestedReplies("$setup\nWhich version are you using?", "How do I configure WireGuard?").isEmpty())
        assertTrue(parser.suggestedReplies("~~~\n$setup\n~~~", "How do I configure WireGuard?").isEmpty())
    }

    @Test fun oneControlForUnfinishedTextAndNoGuessDuringRecovery() {
        val invitation = "Should I continue with the next section?"
        val controls = parser.choices("$answer\n$invitation\nNext questions:\n- How do I check backup integrity?", request, true, true, true)
        assertTrue(controls.showContinue)
        assertTrue(controls.actions.isEmpty())
        assertEquals(ReplyChoices(), parser.choices(invitation, request, false, true, true))
        assertEquals(ReplyChoices(), parser.choices(invitation, request, true, false, false))
        assertTrue(parser.choices("Check the model, then choose Resume review to verify the saved findings.", request, false, true, false).resumeReview)
        assertFalse(parser.shouldShowContinuePrompt(invitation, false, isLastMessage = false))
        assertTrue(parser.shouldShowContinuePrompt("End of part 1 of 3.", false))
        assertFalse(parser.shouldShowContinuePrompt("End of part 3 of 3.", false))
        assertTrue(parser.shouldShowContinuePrompt("Reply ‘continue’ for part 2.", false))
    }

    @Test fun codeQuotesAndExcessiveOutputCannotManufactureChips() {
        val hidden = "Next questions:\n- How can I test Android backup restore?"
        for (text in listOf("~~~~\n~~~\n$hidden\n~~~~", "> Next questions:\n> - How can I test Android backup restore?", "x".repeat(150_000) + "\n$hidden")) {
            assertTrue(parser.suggestedReplies(text, request).isEmpty())
        }
        assertTrue(replies("Please send my Android backup", "Can you delete the Android backup?").isEmpty())
    }

    @Test fun sliderChangesTheLeadingQuestionAndBreadthForTheSameTurn() {
        val text = """
            Android backup restore can stall during database validation. A disk check can isolate storage errors.

            Next questions:
            - **Start backup:** How do I start Android backup restore safely?
            - **Verify restore:** How can I verify Android backup restore?
            - **Restore delays:** Why does Android backup restore take longer?
            - **Compare methods:** What are the trade-offs between Android backup restore methods?
            - **Evidence:** What evidence supports this Android backup restore diagnosis?
            - **Change diagnosis:** What would change this Android backup restore diagnosis?
        """.trimIndent()
        val expected = listOf("Start Backup", "Verify Restore", "Restore Delays", "Compare Methods", "Evidence", "Change Diagnosis")
        val results = (0..5).map { position ->
            val level = IntelligenceEffort.fromSlider(position, ultraEnabled = true)
            parser.choices(text, request, true, true, true, level)
        }
        assertEquals(expected, results.map { it.actions.first().label })
        val questions = text.lines().filter { it.startsWith("- ") }.map { it.substringAfter("** ") }
        assertEquals(questions, results.map { it.actions.first().actionPrompt })
        results.forEachIndexed { position, result ->
            assertEquals("Please answer this follow-up directly: ${questions[position]}", parser.answerRequest(result.actions.first().actionPrompt))
        }
        assertEquals(listOf(1, 2, 3, 3, 3, 3), results.map { it.actions.size })
        assertFalse(results.first().canAskAll)
        assertTrue(results.last().canAskAll)
        assertEquals(results[2], parser.choices(text, request, true, true, true))
        assertEquals(results[4], parser.choices(text, request, true, true, true, IntelligenceEffort.fromSlider(5, false)))
    }

    @Test fun everyLevelProtectsRealChoicesContinuationAndUnsupportedDetails() {
        val alternatives = "Would you like me to compare backup methods or explain storage errors?"
        val invalid = "$answer\nNext questions:\n- **Backup:** Where can I eat in Rome?\n- Can I recover my Pixel 11 backup?"
        IntelligenceEffort.entries.forEach { level ->
            val decision = parser.choices(alternatives, request, true, true, true, level)
            assertEquals(2, decision.actions.size)
            assertFalse(decision.canAskAll)
            assertTrue(parser.choices(invalid, request, true, true, true, level).actions.isEmpty())
            assertTrue(parser.choices("End of part 1 of 2.", request, true, true, true, level).showContinue)
            assertEquals(ReplyChoices(), parser.choices(answer, request, true, false, false, level))
            assertEquals(ReplyChoices(), parser.choices(answer, request, false, true, true, level))
        }
    }

    @Test fun localOnlyAnswersAdaptWithoutInventingMoreQuestions() {
        val text = "Enable **WireGuard** in the network settings and choose the tunnel. The status screen will show when the connection is active."
        val prompts = IntelligenceEffort.entries.map { level ->
            parser.suggestedReplies(text, "How do I configure WireGuard?", level).single().actionPrompt
        }
        assertEquals(6, prompts.distinct().size)
        assertTrue(prompts.all { it.contains("WireGuard") && parser.answerRequest(it) != null })
        assertTrue(prompts.first().contains("simplest working example"))
        assertTrue(prompts.last().contains("conditions"))
    }

    @Test fun effortCannotMakeGenericOverlapOrInventedLabelsRelevant() {
        val text = """
            Check the archive for corruption before trying Android backup restore.
            Next questions:
            - **Android backup:** Which evidence should I check for a flight delay?
            - **Android 99 backup:** How can I check Android backup integrity?
        """.trimIndent()
        for (level in IntelligenceEffort.entries) {
            val choice = parser.suggestedReplies(text, request, level).single()
            assertEquals("How can I check Android backup integrity?", choice.actionPrompt)
            assertFalse(choice.label.contains("99"))
        }
    }

    @Test fun localComparisonUsesOnlyTheTwoNamedAlternativesFromTheRequest() {
        val text = "Use **Kotlin** for a concise syntax and **Java** for broad compatibility with the existing Android codebase."
        val comparison = parser.suggestedReplies(text, "Compare Kotlin vs Java", IntelligenceEffort.ULTRA).single()
        assertTrue(comparison.actionPrompt.contains("Kotlin and Java"))
        assertFalse(comparison.actionPrompt.contains("Android"))
        val setup = "How can I configure WireGuard?"
        val longGoal = "$setup\n" + "details ".repeat(750)
        val answer = "The tunnel can use **WireGuard** for the connection. Choose the network and check when the connection becomes active."
        assertTrue(parser.suggestedReplies(answer, longGoal, IntelligenceEffort.INSTANT).single().actionPrompt.contains("WireGuard"))
    }
}
