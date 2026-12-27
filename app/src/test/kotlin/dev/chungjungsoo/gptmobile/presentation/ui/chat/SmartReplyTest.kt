package dev.chungjungsoo.gptmobile.presentation.ui.chat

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
}
