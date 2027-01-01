package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatResponseActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedReplyContextTest {
    @Test fun singleAndBatchTapsKeepOnlyTheRelevantHistory() {
        val turns = listOf("History of Portugal", "How does Room handle transactions?")
        val single = requireNotNull(ChatResponseActionParser.answerRequest("What happens if a write fails?"))
        val batch = requireNotNull(ChatResponseActionParser.answerRequest("Please address each of these: How do rollbacks work?; Can I nest transactions?"))
        assertEquals(listOf(1), CombinedTaskContract.relevantHistoryIndices(single, turns))
        assertEquals(listOf(1, 2), CombinedTaskContract.relevantHistoryIndices(batch, turns + single))
        assertEquals("FOLLOW_UP", CombinedTaskContract.from(single, turns.last()).relationship)
        assertTrue(CombinedTaskContract.relevantHistoryIndices("What is a compiler?", turns + single).isEmpty())
    }

    @Test fun promptKeepsTheSharedQuestionFormatAndAnswerFirstPolicy() {
        val instructions = IntelligenceEffort.entries.take(6).map { effort ->
            val policy = ReplyPolicy.forEffort(effort)
            val prompt = policy.instruction()
            assertTrue(prompt.contains("Finish the answer first"))
            assertTrue(prompt.contains("Next questions:"))
            assertTrue(prompt.contains("Never assume user facts"))
            assertTrue(prompt.contains(policy.focus.first().instruction))
            assertTrue(ChatResponseActionParser.buildLocalQuickReplyPrompt("Example", effort).contains(policy.focus.first().instruction))
            prompt
        }
        assertEquals(6, instructions.distinct().size)
        assertEquals(ReplyPolicy.forEffort(IntelligenceEffort.BALANCED), ReplyPolicy.forEffort(null))
        assertEquals(ReplyPolicy.forEffort(IntelligenceEffort.PRO), ReplyPolicy.forEffort(IntelligenceEffort.ULTRA.availableWhen(false)))
    }
}
