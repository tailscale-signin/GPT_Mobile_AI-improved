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
        val results = (0..6).map { position ->
            val level = IntelligenceEffort.fromSlider(position, ultraEnabled = true)
            parser.choices(text, request, true, true, true, level)
        }
        assertEquals(expected.take(2) + expected[2] + expected.drop(2), results.map { it.actions.first().label })
        val questions = text.lines().filter { it.startsWith("- ") }.map { it.substringAfter("** ") }.let { it.take(2) + it[2] + it.drop(2) }
        assertEquals(questions, results.map { it.actions.first().actionPrompt })
        results.forEachIndexed { position, result ->
            assertEquals("Please answer this follow-up directly: ${questions[position]}", parser.answerRequest(result.actions.first().actionPrompt))
        }
        assertEquals(listOf(1, 2, 3, 3, 3, 3, 3), results.map { it.actions.size })
        assertFalse(results.first().canAskAll)
        assertTrue(results.last().canAskAll)
        assertEquals(results[2], parser.choices(text, request, true, true, true))
        assertEquals(results[5], parser.choices(text, request, true, true, true, IntelligenceEffort.fromSlider(5, false)))
    }

    @Test fun aSingleInstantQuestionCanGainOneDistinctAngleFromTheSameAnswer() {
        val text = """
            Enable **WireGuard** in the network settings and choose the tunnel. The status screen will show when the connection is active.
            Next questions:
            - **Tunnel example:** What is a practical example of a WireGuard tunnel?
        """.trimIndent()
        val prompt = "How do I configure WireGuard?"
        val buttons = IntelligenceEffort.entries.take(6).map { parser.suggestedReplies(text, prompt, it) }
        val original = buttons.first().single()
        assertEquals("Tunnel Example", original.label)
        assertEquals(6, buttons.map { it.first().actionPrompt }.distinct().size)
        for (result in buttons.drop(1)) {
            assertEquals(2, result.size)
            assertEquals(original, result.last())
            assertTrue("WireGuard" in result.first().actionPrompt)
            assertTrue(parser.answerRequest(result.first().actionPrompt) != null)
        }
        assertTrue("evidence" in buttons[4].first().label.lowercase())
        assertTrue("assumptions" in buttons[5].first().label.lowercase())
    }

    @Test fun raisingEffortDoesNotPadAnAlreadyUsefulOrPartiallyRejectedSection() {
        val setup = "Enable **WireGuard** in the network settings and choose the tunnel. The status screen will show when the connection is active."
        val prompt = "How do I configure WireGuard?"
        val evidence = "What evidence supports the WireGuard setup?"
        val section = "$setup\nNext questions:\n- $evidence"
        assertEquals(evidence, parser.suggestedReplies(section, prompt, IntelligenceEffort.PRO).single().actionPrompt)
        val check = "How can I confirm the WireGuard tunnel is active?"
        assertEquals(check, parser.suggestedReplies(section.replace(evidence, check), prompt, IntelligenceEffort.BALANCED).single().actionPrompt)
        val rejected = "Please delete the WireGuard tunnel?"
        assertTrue(parser.suggestedReplies("$setup\nNext questions:\n- $rejected", prompt, IntelligenceEffort.ULTRA).isEmpty())
        assertEquals(evidence, parser.suggestedReplies("$section\n- $rejected", prompt, IntelligenceEffort.ULTRA).single().actionPrompt)
        assertTrue(parser.suggestedReplies("$setup\nNext questions:\n- How do I book flights?", prompt, IntelligenceEffort.ULTRA).isEmpty())
        assertTrue(parser.suggestedReplies(section, "$prompt No follow-ups.", IntelligenceEffort.ULTRA).isEmpty())
    }

    @Test fun everyLevelProtectsRealChoicesContinuationAndUnsupportedDetails() {
        val alternatives = "Would you like me to compare backup methods or explain storage errors?"
        val invalid = "$answer\nNext questions:\n- **Backup:** Where can I eat in Rome?\n- Can I recover my Pixel 11 backup?"
        IntelligenceEffort.entries.take(6).forEach { level ->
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
        val prompts = IntelligenceEffort.entries.take(6).map { level ->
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
        for (level in IntelligenceEffort.entries.take(6)) {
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

    @Test fun comparisonsFollowTheRequestedPairInsteadOfTheLongestPlatformName() {
        val text = "Use Kotlin for a concise syntax and Java for broad compatibility with the existing Android codebase."
        val prompt = "Compare Kotlin vs. Java for Android development"
        val buttons = IntelligenceEffort.entries.take(6).map { level ->
            parser.suggestedReplies(text, prompt, level).single()
        }
        val questions = buttons.map { it.actionPrompt }
        assertEquals(6, buttons.map { it.label }.distinct().size)
        assertTrue(buttons.all { "Kotlin vs Java" in it.label })
        assertEquals(6, questions.distinct().size)
        assertTrue(questions.all { "Kotlin" in it && "Java" in it && "Android" !in it && parser.answerRequest(it) != null })
        val reversed = parser.suggestedReplies(text, "For Android, what is the difference between Java and Kotlin?", IntelligenceEffort.ULTRA)
        assertTrue("between Java and Kotlin" in reversed.single().actionPrompt)
        assertTrue(parser.suggestedReplies(text, "Compare Kotlin vs Scala for Android").isEmpty())
    }

    @Test fun aSharedPlatformIsInsufficientForANewUnrelatedSubject() {
        val actions = replies(
            "What evidence supports Android hotel deals in Rome?",
            "What benefits do Android airline apps offer?",
            "Which Android backup restore logs identify database validation failures?"
        )
        assertEquals(listOf("Which Android backup restore logs identify database validation failures?"), actions.map { it.actionPrompt })
    }

    @Test fun optOutAndExactFormatsSuppressBothGeneratedAndLocalSuggestions() {
        val setup = "Enable **WireGuard** in the network settings and choose the tunnel. The status screen will show when the connection is active."
        for (rule in listOf("Return only valid JSON.", "Answer in exactly 20 words.", "Keep it under three sentences.", "Don't ask any follow-up questions.", "Without suggested replies.")) {
            val prompt = "How do I configure WireGuard? $rule"
            assertTrue(rule, parser.suggestedReplies(setup, prompt, IntelligenceEffort.ULTRA).isEmpty())
            assertTrue(rule, parser.suggestedReplies("$setup\nNext questions:\n- How do I verify WireGuard?", prompt).isEmpty())
        }
    }

    @Test fun mixedCaseAndNumericDeviceNamesRequireEvidenceOfOwnership() {
        val question = "How can I restore the Android backup on my iPhone?"
        assertTrue(replies(question, "How do I restore a backup on my S24?", "Can I recover the backup from my previous Galaxy?").isEmpty())
        assertTrue(replies("How can I restore the backup on my Pixel?", prompt = "Back up my PixelBook").isEmpty())
        assertEquals(question, replies(question, prompt = "How can I transfer an Android backup to my iPhone?").single().actionPrompt)
    }

    @Test fun aSharedNamedConceptSupportsAnExplanatoryFollowUpWithoutAModelSection() {
        val text = "**Room** provides a type-safe layer over the database and checks queries before the app runs on a device."
        assertTrue(parser.suggestedReplies(text, "What is Room?").single().actionPrompt.contains("Room"))
        assertTrue(parser.suggestedReplies(text, "What is SQLite?").isEmpty())
    }

    @Test fun explanationsAndResearchChangeTheVisibleQuestionAtEveryEffort() {
        val text = "Room provides a type-safe layer over the database and checks queries before the app runs on a device."
        for (prompt in listOf("What is Room?", "Explain the research about Room")) {
            val buttons = IntelligenceEffort.entries.take(6).map { level -> parser.suggestedReplies(text, prompt, level).single() }
            assertEquals(6, buttons.map { it.label }.distinct().size)
            assertEquals(6, buttons.map { it.actionPrompt }.distinct().size)
            assertTrue(buttons.all { "Room" in it.actionPrompt && parser.answerRequest(it.actionPrompt) != null })
        }
    }

    @Test fun everyCombinedSectionContributesEvidenceButQuestionsCannotSupportEachOther() {
        val text = """
            Room transactions use a journal.
            Next questions:
            - How do I test Room transactions?
            - How does pagination affect export?
            DataStore serializes settings updates.
            Next questions:
            - How does DataStore serialize updates?
            - Which export methods need pagination?
        """.trimIndent()
        val actual = parser.suggestedReplies(text, "Compare storage approaches").map { it.actionPrompt }
        assertEquals(setOf("How do I test Room transactions?", "How does DataStore serialize updates?"), actual.toSet())
    }

    @Test fun summariesAndIncompleteOffersAreNotDecisions() {
        val list = "\n- Cloud backup\n- Local backup"
        for (text in listOf(
            "Android backup options include:$list",
            "Choose an option:$list\nThese are the two main categories.",
            "Choose an option:$list\n- Delete all backup files"
        )) {
            assertTrue(text, parser.suggestedReplies(text, request).isEmpty())
        }
        val choices = parser.choices("Choose one:$list\nShould I proceed?", request, true, true, true, IntelligenceEffort.INSTANT)
        assertEquals(listOf("Cloud backup", "Local backup"), choices.actions.map { it.actionPrompt })
        assertFalse(choices.canAskAll)
        assertFalse(choices.showContinue)
    }

    @Test fun politeAndChainedActionsAreRejectedAtExtractionAndDispatch() {
        for (bad in listOf(
            "Can you please delete the backup?",
            "Would you like me to permanently delete the backup?",
            "Would you like me to automatically upload the backup?",
            "Could you immediately erase the backup?",
            "Would you like me to check the backup and then securely wipe it?",
            "Would you like me to explain backup storage and then delete the archive?",
            "Could you kindly upload the backup and send it?",
            "Please explain backups, then publish the archive."
        )) {
            assertNull(bad, parser.answerRequest(bad))
            assertTrue(bad, replies(bad).isEmpty())
            assertNull(parser.answerRequest("Please address each of these: How do I test the backup?; $bad"))
        }
        assertTrue(parser.extractDynamicActions("Would you like me to permanently delete the backup? Yes or no", false).isEmpty())
        assertNull(parser.answerRequest("Please automatically upload the backup."))
        assertEquals("Please briefly explain backup storage.", parser.answerRequest("Would you like me to briefly explain backup storage?"))
        val educational = "How can I delete a damaged backup and install the update safely?"
        assertEquals(educational, replies(educational).single().actionPrompt)
    }

    @Test fun modelHeadingsCannotImpersonateAppControlsOrTriggerDesignCommands() {
        for (label in listOf("Continue", "Resume review", "Ask all")) {
            val actual = replies("**$label:** How do I check backup integrity?").single()
            assertFalse(actual.label.equals(label, ignoreCase = true))
        }
        assertNull(parser.answerRequest("Implement everything"))
        assertNull(parser.answerRequest("Please implement selected"))
        assertTrue(replies("Can you implement all backup changes?").isEmpty())
    }
}
