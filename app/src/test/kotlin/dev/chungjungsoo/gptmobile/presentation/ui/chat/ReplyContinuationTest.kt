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
        assertTrue(ReplyContinuation.canResumeReview("**Task paused.** REASONING_CAPABILITY_UNVERIFIED\nCheck your profile."))
        assertTrue(ReplyContinuation.canResumeReview("The saved review is paused. Choose Resume review to continue."))
        assertFalse(ReplyContinuation.canResumeReview("```text\nChoose Resume review to continue.\n```"))
        assertFalse(ReplyContinuation.canResumeReview("> Choose Resume review to continue."))
        assertFalse(offersContinue("The saved review is paused. Choose Resume review to continue."))
    }
}
