package dev.chungjungsoo.gptmobile.presentation.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyContinuationTest {
    private fun offersContinue(text: String) = ReplyContinuation.shouldContinue(text, isLoading = false, isLastMessage = true)

    @Test
    fun onlyTheLatestFinishedReplyCanInviteContinuation() {
        val invitation = "Would you like me to continue?"
        assertFalse(ReplyContinuation.shouldContinue(invitation, isLoading = true, isLastMessage = true))
        assertFalse(ReplyContinuation.shouldContinue(invitation, isLoading = false, isLastMessage = false))
        assertFalse(offersContinue("Would you like me to continue? I covered the rest below."))
        assertFalse(offersContinue("Would you like me to continue?\n\nAll three sections are complete."))
        assertTrue(offersContinue("Part one is complete. **Would you like me to continue with part 2?**"))
        assertTrue(offersContinue("Shall we move on to the next section?"))
        assertTrue(offersContinue("Part one covered git push. Should I continue with part 2?"))
        assertTrue(offersContinue("Reply with ‘continue’ to proceed."))
        assertTrue(offersContinue("Let me know if you’d like me to keep going."))
        assertTrue(offersContinue("Should I continue?\n\n**Next questions:**\n- How can I check the result?"))
    }

    @Test
    fun multipartInvitationsNeedAnActualRemainingPart() {
        assertTrue(offersContinue("**End of part 2/4.**"))
        assertTrue(offersContinue("Would you like to see the next chapter?"))
        assertTrue(offersContinue("Would you like me to continue with part 2 of 4?"))
        assertTrue(offersContinue("Let me know if you’d like me to continue with the remaining steps."))
        assertTrue(offersContinue("Just say `continue` for the rest."))
        assertFalse(offersContinue("Part 4 / 4"))
        assertFalse(offersContinue("Part 5/4"))
        assertFalse(offersContinue("Part 0/4"))
        assertFalse(offersContinue("Part 2/4. All sections are now complete."))
    }

    @Test
    fun suggestedQuestionsDoNotChangeApprovalOrContinuationEvidence() {
        val footer = "\n\n**Next questions:**\n" + "+ How can I check the result?\n".repeat(25)
        assertFalse(offersContinue("I need your approval. Should I continue?$footer"))
        assertFalse(offersContinue("I can wipe the backup. End of part 1/2.$footer"))
        assertFalse(offersContinue("I can reset your settings. Shall I proceed?"))
        assertTrue(offersContinue("Should I continue?$footer"))
        assertTrue(offersContinue("Should I continue?\nNext questions:\n**1.** Which permission does the app need?"))
    }

    @Test
    fun instructionsExamplesAndUnresolvedDecisionsAreNotInvitations() {
        listOf(
            "Press Continue to sign in.",
            "To exit the loop, use `continue`.",
            "Do not continue",
            "What happens next?",
            "I need more information before I can continue.",
            "Let me know how you would like to proceed.",
            "Should I proceed with deleting your old backup?",
            "I can delete the older backup. Should I proceed?",
            "I need your permission.\nReply with 'continue' to proceed.",
            "Which branch would you like me to…",
            "Would you like me to continue or switch to another topic?",
            "Would you like me to continue with the deployment?",
            "Which branch should I continue with?",
            "Example:\nWould you like me to continue?",
            "The prompt reads “Would you like me to continue?”",
            "> Shall I continue?",
            "`Would you like me to continue?`",
            "I meant a single ` character.",
            "Next questions:\n- Should I continue?"
        ).forEach { assertFalse(it, offersContinue(it)) }
    }

    @Test
    fun pendingConsentTakesPriorityOverEveryContinuationSignal() {
        listOf(
            "This permanently deletes the backup. Should I proceed?",
            "That will delete the old backups. Should I continue?",
            "Your backup will be overwritten. Should I continue?",
            "Running the next command will delete all files. Continue?",
            "Would you like me to delete the old backup? Should I proceed?",
            "Please grant me permission. Should I continue?",
            "I need your permission to",
            "Your approval is required before I can proceed with",
            "I need your permission.\n```kotlin\nval action ="
        ).forEach { assertFalse(it, offersContinue(it)) }
        assertTrue(offersContinue("Why should I grant storage permission? Here’s the first answer. Would you like me to continue with part 2?"))
        assertTrue(offersContinue("This section explains Android backup restore. Should I continue?"))
    }

    @Test
    fun unfinishedLookingTitlesAndChoicesDoNotOverrideRealOptions() {
        listOf(
            "Here are two options:\n- Explain Android backup\n- Explain what the Android backup is used for",
            "Choose one:\n1. Explain the setup\n2. Explore alternatives\nShould I proceed?",
            "### What Android backup is used for",
            "Example:\n    ```kotlin",
            "1. **Continue?**"
        ).forEach { assertFalse(it, offersContinue(it)) }
    }

    @Test
    fun markdownAndSoftInvitationsPreserveActualRemainingSections() {
        listOf(
            "### End of Part 1 of 2\n---",
            "Would you like me to continue? (Yes or No?)",
            "*Would you like me to continue with the rest of the guide?*",
            "If you’d like, I can continue with part 2.",
            "I can continue with part two if you want.",
            "Would you like me to continue with the remaining 3 steps?"
        ).forEach { assertTrue(it, offersContinue(it)) }
        assertFalse(offersContinue("### End of Part 2 of 2\n---"))
        assertFalse(offersContinue("If you’d like, I can continue with the deployment."))
        assertFalse(offersContinue("I can continue with part 2 or choose a different topic if you’d like."))
    }

    @Test
    fun incompleteFencesRespectTheirMarkerAndOpeningLength() {
        assertTrue(offersContinue("~~~json\n{"))
        assertTrue(offersContinue("````markdown\n```\nExample\n```"))
        assertFalse(offersContinue("````markdown\n```\nExample\n```\n````"))
        assertFalse(offersContinue("~~~text\nShould I continue?\n~~~~"))
        assertFalse(offersContinue("```kotlin\nval text = \"`\"\n```"))
        assertTrue(offersContinue("```kotlin\nval x = 4\n```\nShould I continue?"))
        assertFalse(offersContinue("```text\n" + "x".repeat(100_000) + "\n```"))
    }

    @Test
    fun punctuationAloneDoesNotProveAnAnswerWasCutOff() {
        assertFalse(offersContinue("And so it goes…"))
        assertFalse(offersContinue("Waiting for a response..."))
        assertFalse(offersContinue("Examples include A, B, C..."))
        assertTrue(offersContinue("Here is step 1 and..."))
        assertTrue(offersContinue("The build failed because…"))
        assertTrue(offersContinue("This happens when the app tries to"))
    }

    @Test
    fun reviewRecoveryIsDistinctFromConversationalContinuation() {
        val recovery = "The answer review could not finish. The draft remains unverified, and no GitHub completion is claimed. " +
            "Choose Resume review to recheck the review configuration. Saved operations are retained. " +
            "Explicit resumption revalidates the review configuration and reuses receipts; completed operations are not repeated.\n\n" +
            "Recorded failure: `GITHUB_REVIEW_INVALID_VERDICT`."
        assertTrue(ReplyContinuation.canResumeReview(recovery))
        assertFalse(offersContinue(recovery))
        assertFalse(ReplyContinuation.canResumeReview("$recovery\nThe final review is complete."))
        assertFalse(ReplyContinuation.canResumeReview("Recorded failure: `GITHUB_REVIEW_INVALID_VERDICT`."))
        assertTrue(ReplyContinuation.canResumeReview("**Task paused.** REASONING_CAPABILITY_UNVERIFIED\nCheck your profile."))
        assertTrue(ReplyContinuation.canResumeReview("The saved review is paused. Choose Resume review to continue."))
        assertFalse(ReplyContinuation.canResumeReview("```text\nChoose Resume review to continue.\n```"))
        assertFalse(ReplyContinuation.canResumeReview("> Choose Resume review to continue."))
        assertFalse(offersContinue("The saved review is paused. Choose Resume review to continue."))
    }
}
