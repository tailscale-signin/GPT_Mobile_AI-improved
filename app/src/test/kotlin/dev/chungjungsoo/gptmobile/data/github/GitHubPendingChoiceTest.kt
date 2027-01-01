package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubPendingChoiceTest {
    private fun decision(recommended: Int? = 0, vararg labels: String = arrayOf("Use PR #4375", "Use PR #4398")) = GitHubChatDecision(
        "choice",
        1,
        2,
        "profile",
        "workspace",
        "Which PR branch should I use?",
        "",
        labels.map { GitHubDecisionOption(it) },
        recommended
    )

    private fun receipt(arguments: String, code: String = "GITHUB_CHOICE_PENDING"): JsonObject = Json.parseToJsonElement(
        """{"trusted":true,"tool":"github_decide","error_code":"$code","arguments":$arguments}"""
    ).jsonObject

    @Test fun aPausedReplyShowsTheQuestionItsOptionsAndHowToAnswer() {
        val arguments = """{"question":"Which PR branch should I use?","options":[{"label":"PR #4375"},{"label":"PR #4398"}],"recommended":0}"""
        val text = GitHubPendingChoice.describe(mapOf("r" to receipt(arguments)))
        assertTrue(text, text.contains("**Which PR branch should I use?**") && text.contains("1. PR #4375 (recommended)") && text.contains("2. PR #4398"))
        assertTrue(text, text.contains("“Continue” uses the recommended option."))
        val open = GitHubPendingChoice.describe(mapOf("r" to receipt(arguments.replace(""","recommended":0""", ""))))
        assertFalse(open, open.contains("Continue") || open.contains("recommended"))
        assertEquals("", GitHubPendingChoice.describe(mapOf("r" to receipt(arguments, "GITHUB_OPERATION_BLOCKED"))))
        assertEquals("", GitHubPendingChoice.describe(mapOf("r" to JsonObject(receipt(arguments) + ("trusted" to JsonPrimitive(false))))))
    }

    @Test fun aTypedReplyAnswersOnlyWhatItNames() {
        val first = GitHubPendingChoice.Reply.Option(0)
        val second = GitHubPendingChoice.Reply.Option(1)
        for (text in listOf("1", "Option 1", "#1", "use pr #4375", "Continue", "continue.", "Yes", "4375")) assertEquals(text, first, GitHubPendingChoice.reply(decision(), text))
        for (text in listOf("2", "PR #4398", "Use PR #4398")) assertEquals(text, second, GitHubPendingChoice.reply(decision(), text))
        for (text in listOf("3", "", "Why do you ask?", "Compare 4375 with 4398", "Continue\nand also fix the tests", "Look at issue 4400")) {
            assertEquals(text, GitHubPendingChoice.Reply.Unrelated, GitHubPendingChoice.reply(decision(), text))
        }
    }

    @Test fun theNewestOpenQuestionOfThisConversationIsAnswered() {
        val older = decision()
        val newer = decision().copy(id = "newer", sourceMessageId = 9)
        fun open(vararg decisions: GitHubChatDecision) = GitHubPendingChoice.open(decisions.toList(), 1, "workspace")
        assertEquals(newer, open(newer, older))
        assertEquals(older, open(older, newer.copy(answer = "Use PR #4375")))
        assertEquals("Two questions of one message need their own cards", null, open(newer, newer.copy(id = "second")))
        assertEquals(null, open(older.copy(chatId = 5), older.copy(workspace = "other"), older.copy(cancelled = true)))
    }

    @Test fun continueNeverPicksAnOptionThatWasNotRecommended() {
        assertEquals(GitHubPendingChoice.Reply.NeedsChoice, GitHubPendingChoice.reply(decision(recommended = null), "Continue"))
        val value = decision().copy(options = listOf(GitHubDecisionOption("Enter a branch", enterValue = true), GitHubDecisionOption("Stop")))
        assertEquals("A value still has to be entered", GitHubPendingChoice.Reply.NeedsChoice, GitHubPendingChoice.reply(value, "Continue"))
        assertEquals(GitHubPendingChoice.Reply.Unrelated, GitHubPendingChoice.reply(decision().copy(answer = "Use PR #4375"), "Continue"))
        assertEquals("An exact write is confirmed on its own card", GitHubPendingChoice.Reply.Unrelated, GitHubPendingChoice.reply(decision().copy(fixturePlan = JsonObject(emptyMap())), "Continue"))
    }

    @Test fun savedQuestionDisplaysWithoutElevatingAnUntrustedEvidenceReceipt() {
        val saved = decision(1, "Verified fixes only", "Mitigate each report", "Close after any action").copy(question = "How should I handle these reports?")
        val output = GitHubPendingChoice.describeSaved(saved)
        assertTrue(output, output.contains(saved.question))
        assertTrue(output, output.contains("2. Mitigate each report (recommended)"))
        assertTrue(output, output.contains("3. Close after any action"))
        assertTrue(output, output.contains("reply with its number"))
        assertEquals("", GitHubPendingChoice.describeSaved(saved.copy(answer = "Mitigate each report")))
        assertEquals("", GitHubPendingChoice.describeSaved(saved.copy(cancelled = true)))
        assertFalse(GitHubPendingChoice.describeSaved(saved.copy(fixturePlan = JsonObject(emptyMap()))).contains("reply with its number"))
        assertFalse(GitHubPendingChoice.describeSaved(saved.copy(options = listOf(GitHubDecisionOption("Enter", enterValue = true), GitHubDecisionOption("Stop")))).contains("Continue"))
    }

    @Test fun typedRepliesCannotGuessBetweenCardsOrUseAnImportedConversationId() {
        val original = decision().copy(conversationIdentity = "original")
        val another = original.copy(id = "other", sourceMessageId = 8)
        fun visible(vararg choices: GitHubChatDecision) = GitHubPendingChoice.unambiguous(choices.toList(), 1, "workspace", "original")
        assertEquals(null, visible(original, another))
        assertEquals(null, visible(original.copy(conversationIdentity = "imported")))
        assertEquals(original, visible(original, another.copy(answer = "done")))
        assertEquals(null, visible(original.copy(workspace = "other")))
    }
}
